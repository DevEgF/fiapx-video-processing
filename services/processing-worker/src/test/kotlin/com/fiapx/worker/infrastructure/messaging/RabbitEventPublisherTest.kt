package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.domain.ProcessingStarted
import com.fiapx.worker.domain.PublishFailedException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.amqp.AmqpConnectException
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.ReturnedMessage
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A decisão de o que conta como publicado: só a confirmação positiva, sem devolução por falta de rota, dentro do
 * prazo. Cada ramo de falha é produzido como o Spring AMQP o entrega (confirmação negativa, devolução, silêncio,
 * exceção de conexão). O comportamento contra o broker de verdade está no `WorkerFlowIT`.
 */
class RabbitEventPublisherTest {

	private val event = ProcessingStarted(UUID.randomUUID(), Instant.parse("2026-11-23T14:05:14.102Z"), UUID.randomUUID())

	private fun publisher(timeout: Duration = Duration.ofMillis(300), onSend: (String, String, Message, CorrelationData) -> Unit) =
		RabbitEventPublisher(
			object : RabbitTemplate() {
				override fun send(exchange: String?, routingKey: String?, message: Message, correlationData: CorrelationData?) {
					onSend(checkNotNull(exchange), checkNotNull(routingKey), message, checkNotNull(correlationData))
				}
			},
			"fiapx.video",
			timeout,
			EventSerializer(JsonMapper.builder().build()),
		)

	@Test
	fun `a positive confirmation is a success and the message is persistent JSON with the event id as message id`() {
		var sent: Message? = null
		var target: Pair<String, String>? = null

		publisher { exchange, key, message, correlation ->
			sent = message
			target = exchange to key
			correlation.future.complete(CorrelationData.Confirm(true, null))
		}.publish(event)

		assertEquals("fiapx.video" to "video.processing.started", target)
		val message = assertNotNull(sent)
		assertContains(String(message.body, Charsets.UTF_8), event.videoId.toString())
		assertEquals("application/json", message.messageProperties.contentType)
		assertEquals(MessageDeliveryMode.PERSISTENT, message.messageProperties.deliveryMode)
		assertEquals(event.eventId.toString(), message.messageProperties.messageId)
	}

	@Test
	fun `a negative confirmation is a failure with the broker reason`() {
		val failure = assertThrows<PublishFailedException> {
			publisher { _, _, _, correlation -> correlation.future.complete(CorrelationData.Confirm(false, "fila cheia")) }.publish(event)
		}

		assertContains(failure.message!!, "fila cheia")
	}

	@Test
	fun `a message returned for lack of a route is a failure even when the broker then confirms it`() {
		val failure = assertThrows<PublishFailedException> {
			publisher { exchange, key, message, correlation ->
				correlation.setReturned(ReturnedMessage(message, 312, "NO_ROUTE", exchange, key))
				correlation.future.complete(CorrelationData.Confirm(true, null))
			}.publish(event)
		}

		assertContains(failure.message!!, "NO_ROUTE")
	}

	@Test
	fun `silence from the broker is a failure after the timeout`() {
		val started = System.nanoTime()

		assertThrows<PublishFailedException> { publisher(Duration.ofMillis(200)) { _, _, _, _ -> }.publish(event) }

		val waitedMillis = (System.nanoTime() - started) / 1_000_000
		assertEquals(true, waitedMillis >= 200, "esperou só $waitedMillis ms")
	}

	@Test
	fun `a connection failure while sending is a failure`() {
		val cause = AmqpConnectException(IOException("recusada"))

		val failure = assertThrows<PublishFailedException> { publisher { _, _, _, _ -> throw cause }.publish(event) }

		assertEquals(cause, failure.cause)
	}

	@Test
	fun `a confirmation that completes exceptionally is a failure`() {
		assertThrows<PublishFailedException> {
			publisher { _, _, _, correlation -> correlation.future.completeExceptionally(IllegalStateException("canal fechado")) }.publish(event)
		}
	}
}
