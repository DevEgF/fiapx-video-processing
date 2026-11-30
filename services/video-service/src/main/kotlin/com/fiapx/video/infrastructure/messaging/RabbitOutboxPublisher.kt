package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.PublishFailedException
import org.springframework.amqp.AmqpException
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageBuilder
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.MessageProperties
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Publica uma linha do outbox e espera a confirmação do broker. O [RabbitTemplate] vem configurado com
 * confirmação correlacionada e `mandatory=true`, então:
 * - sem a confirmação positiva dentro de [confirmTimeout] (silêncio, nack, conexão que cai), é falha;
 * - mensagem devolvida por falta de rota é falha, mesmo que o broker a confirme em seguida: o Spring AMQP
 *   grava a devolução em [CorrelationData.getReturned] antes de completar a confirmação.
 * Só o retorno normal deste método autoriza marcar a linha como publicada.
 */
class RabbitOutboxPublisher(
	private val rabbitTemplate: RabbitTemplate,
	private val exchange: String,
	private val confirmTimeout: Duration,
) : OutboxPublisher {

	init {
		// A devolução chega a quem publica pelo CorrelationData; o callback existe só para o Spring AMQP não
		// registrar "Returned message but no callback available" a cada mensagem sem rota (o relé já registra a falha).
		rabbitTemplate.setReturnsCallback { returned ->
			log.debug("outbox.returned replyCode={} replyText={} routingKey={}", returned.replyCode, returned.replyText, returned.routingKey)
		}
	}

	override fun publish(entry: OutboxEntry) {
		val message: Message = MessageBuilder.withBody(entry.payload.toByteArray(Charsets.UTF_8))
			.setContentType(MessageProperties.CONTENT_TYPE_JSON)
			.setContentEncoding(Charsets.UTF_8.name())
			.setDeliveryMode(MessageDeliveryMode.PERSISTENT)
			.setMessageId(entry.id.toString())
			.build()
		val correlation = CorrelationData(entry.id.toString())
		try {
			rabbitTemplate.send(exchange, entry.routingKey, message, correlation)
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

	private companion object {
		val log = LoggerFactory.getLogger(RabbitOutboxPublisher::class.java)
	}
}
