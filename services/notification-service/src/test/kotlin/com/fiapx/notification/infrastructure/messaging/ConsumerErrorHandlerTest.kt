package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.support.LogCapture
import org.junit.jupiter.api.Test
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import org.springframework.amqp.listener.ListenerExecutionFailedException
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** O que o contêiner de escuta faz com uma exceção que escapa do consumidor: só as duas esperadas passam em silêncio. */
class ConsumerErrorHandlerTest {

	private val handler = ConsumerErrorHandler()
	private val logger = ConsumerErrorHandler::class.java.name

	private fun wrapped(cause: Throwable) = ListenerExecutionFailedException("falha", cause)

	@Test
	fun `the two expected exceptions were already logged by whoever threw them, so the handler stays quiet`() {
		val events = LogCapture.capturing(logger) { logs ->
			handler.handleError(wrapped(AmqpRejectAndDontRequeueException("malformada")))
			handler.handleError(wrapped(ImmediateRequeueAmqpException("e-mail fora")))
			logs.events
		}

		assertTrue(events.isEmpty())
	}

	@Test
	fun `any other exception that escapes the consumer is an error with its stack trace`() {
		val events = LogCapture.capturing(logger) { logs ->
			handler.handleError(wrapped(IllegalStateException("defeito inesperado")))
			logs.events
		}

		val event = events.single()
		assertEquals("ERROR", event.level.toString())
		assertEquals(ListenerExecutionFailedException::class.java.name, assertNotNull(event.throwableProxy).className)
	}
}
