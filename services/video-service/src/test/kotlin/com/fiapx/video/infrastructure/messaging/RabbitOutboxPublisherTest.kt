package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.PublishFailedException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.amqp.AmqpConnectException
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageDeliveryMode
import org.springframework.amqp.core.ReturnedMessage
import org.springframework.amqp.rabbit.connection.CorrelationData
import org.springframework.amqp.rabbit.core.RabbitTemplate
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A decisão de o que conta como publicada: só a confirmação positiva, sem devolução por falta de rota,
 * dentro do prazo. Cada ramo de falha é produzido aqui exatamente como o Spring AMQP o entrega
 * (confirmação negativa, devolução, silêncio, exceção de conexão). O comportamento contra o broker de
 * verdade (parado, sem rota, confirmado) está no `OutboxRelayIT`.
 */
class RabbitOutboxPublisherTest {

	private val entry = OutboxEntry(UUID.randomUUID(), "video.uploaded", """{"videoId":"x"}""", Instant.now())

	private fun publisher(timeout: Duration = Duration.ofMillis(300), onSend: (String, String, Message, CorrelationData) -> Unit) =
		RabbitOutboxPublisher(
			object : RabbitTemplate() {
				override fun send(exchange: String?, routingKey: String?, message: Message, correlationData: CorrelationData?) {
					onSend(checkNotNull(exchange), checkNotNull(routingKey), message, checkNotNull(correlationData))
				}
			},
			"fiapx.video",
			timeout,
		)

	@Test
	fun `a positive confirmation is a success and the message is persistent JSON with the event id as message id`() {
		var sent: Message? = null
		var target: Pair<String, String>? = null

		publisher { exchange, key, message, correlation ->
			sent = message
			target = exchange to key
			correlation.future.complete(CorrelationData.Confirm(true, null))
		}.publish(entry)

		assertEquals("fiapx.video" to "video.uploaded", target)
		val message = assertNotNull(sent)
		assertEquals("""{"videoId":"x"}""", String(message.body, Charsets.UTF_8))
		assertEquals("application/json", message.messageProperties.contentType)
		assertEquals(MessageDeliveryMode.PERSISTENT, message.messageProperties.receivedDeliveryMode ?: message.messageProperties.deliveryMode)
		assertEquals(entry.id.toString(), message.messageProperties.messageId)
	}

	@Test
	fun `a negative confirmation is a failure with the broker reason`() {
		val failure = assertThrows<PublishFailedException> {
			publisher { _, _, _, correlation -> correlation.future.complete(CorrelationData.Confirm(false, "fila cheia")) }.publish(entry)
		}

		assertContains(failure.message!!, "fila cheia")
		assertTrue(failure.rowSpecific, "a recusa é daquela linha")
	}

	@Test
	fun `a message returned for lack of a route is a failure even when the broker then confirms it`() {
		val failure = assertThrows<PublishFailedException> {
			publisher { exchange, key, message, correlation ->
				correlation.setReturned(ReturnedMessage(message, 312, "NO_ROUTE", exchange, key))
				correlation.future.complete(CorrelationData.Confirm(true, null))
			}.publish(entry)
		}

		assertContains(failure.message!!, "NO_ROUTE")
		assertTrue(failure.rowSpecific, "a falta de rota é daquela linha")
	}

	@Test
	fun `silence from the broker is a failure after the timeout`() {
		val started = System.nanoTime()

		val failure = assertThrows<PublishFailedException> { publisher(Duration.ofMillis(200)) { _, _, _, _ -> }.publish(entry) }

		assertFalse(failure.rowSpecific, "o prazo esgotado é do broker inteiro")

		val waitedMillis = (System.nanoTime() - started) / 1_000_000
		assertEquals(true, waitedMillis >= 200, "esperou só $waitedMillis ms")
	}

	@Test
	fun `a connection failure while sending is a failure`() {
		val cause = AmqpConnectException(IOException("recusada"))

		val failure = assertThrows<PublishFailedException> { publisher { _, _, _, _ -> throw cause }.publish(entry) }

		assertEquals(cause, failure.cause)
		assertFalse(failure.rowSpecific, "a conexão é do broker inteiro")
	}

	@Test
	fun `a confirmation that completes exceptionally is a failure`() {
		val failure = assertThrows<PublishFailedException> {
			publisher { _, _, _, correlation -> correlation.future.completeExceptionally(IllegalStateException("canal fechado")) }.publish(entry)
		}

		assertFalse(failure.rowSpecific)
	}
}
