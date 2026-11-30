package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.domain.EventPublisher
import com.fiapx.worker.domain.ProcessingEvent
import com.fiapx.worker.domain.PublishFailedException
import org.springframework.amqp.AmqpException
import org.springframework.amqp.core.MessageBuilder
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Publica um evento em `fiapx.video` e espera a confirmação do broker. O [RabbitTemplate] é o do worker (ver
 * `WiringConfiguration`), com `mandatory=true` e a conexão com confirmação correlacionada, então:
 * - sem a confirmação positiva dentro de [confirmTimeout] (silêncio, nack, conexão que cai), é falha;
 * - mensagem devolvida por falta de rota é falha, mesmo que o broker a confirme em seguida: o Spring AMQP grava a
 *   devolução em [CorrelationData.getReturned] antes de completar a confirmação.
 * Só o retorno normal deste método autoriza o worker a confirmar a mensagem original.
 */
class RabbitEventPublisher(
	private val rabbitTemplate: RabbitTemplate,
	private val exchange: String,
	private val confirmTimeout: Duration,
	private val serializer: EventSerializer,
) : EventPublisher {

	override fun publish(event: ProcessingEvent) {
		val message = MessageBuilder.withBody(serializer.serialize(event).toByteArray(Charsets.UTF_8))
			.setContentType(MessageProperties.CONTENT_TYPE_JSON)
			.setContentEncoding(Charsets.UTF_8.name())
			.setDeliveryMode(MessageDeliveryMode.PERSISTENT)
			.setMessageId(event.eventId.toString())
			.build()
		val correlation = CorrelationData(event.eventId.toString())
		try {
			rabbitTemplate.send(exchange, event.routingKey, message, correlation)
		} catch (failure: AmqpException) {
			throw PublishFailedException("não foi possível enviar ao broker: ${failure.message}", failure)
		}
		val confirm = awaitConfirm(correlation)
		if (!confirm.ack()) throw PublishFailedException("o broker recusou a mensagem: ${confirm.reason() ?: "sem motivo"}")
		correlation.returned?.let {
			throw PublishFailedException("mensagem sem rota (${it.replyCode} ${it.replyText}) na exchange ${it.exchange} com a chave ${it.routingKey}")
		}
	}

	private fun awaitConfirm(correlation: CorrelationData): CorrelationData.Confirm =
		try {
			correlation.future.get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS)
		} catch (timeout: TimeoutException) {
			throw PublishFailedException("o broker não confirmou em ${confirmTimeout.toMillis()} ms", timeout)
		} catch (failure: ExecutionException) {
			throw PublishFailedException("a confirmação falhou: ${failure.cause?.message}", failure)
		} catch (interrupted: InterruptedException) {
			Thread.currentThread().interrupt()
			throw PublishFailedException("interrompido enquanto esperava a confirmação", interrupted)
		}
}
