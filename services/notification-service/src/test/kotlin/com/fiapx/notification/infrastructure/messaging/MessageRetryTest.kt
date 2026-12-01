package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.support.LogCapture
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DuplicateKeyException
import org.springframework.mail.MailAuthenticationException
import org.springframework.mail.MailSendException
import org.springframework.transaction.IllegalTransactionStateException
import java.net.ConnectException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** A política de falha do consumidor: tentativas locais para o que é transitório, devolução à fila ao esgotar, rejeição para o resto. */
class MessageRetryTest {

	private val sleeps = mutableListOf<Duration>()
	private val retry = MessageRetry(listOf(Duration.ofSeconds(1), Duration.ofSeconds(3))) { sleeps += it }
	private val logger = MessageRetry::class.java.name

	private fun smtpDown() = MailSendException("Mail server connection failed", ConnectException("Connection refused"))

	@Test
	fun `a success returns the value without waiting`() {
		assertEquals("ok", retry.run("teste") { "ok" })
		assertTrue(sleeps.isEmpty())
	}

	@Test
	fun `a transient failure is retried with the configured waits until it succeeds`() {
		var calls = 0

		val result = LogCapture.capturing(logger) { logs ->
			val value = retry.run("teste") {
				calls++
				if (calls < 3) throw smtpDown() else "ok"
			}
			assertEquals(2, logs.events.count { it.formattedMessage.startsWith("message.retry teste attempt=") })
			value
		}

		assertEquals("ok", result)
		assertEquals(3, calls)
		assertEquals(listOf(1L, 3L), sleeps.map { it.seconds })
	}

	@Test
	fun `after 3 attempts the message goes back to the queue, never dropped`() {
		var calls = 0

		val failure = LogCapture.capturing(logger) { logs ->
			val thrown = assertThrows<ImmediateRequeueAmqpException> {
				retry.run("teste") {
					calls++
					throw DataAccessResourceFailureException("banco fora")
				}
			}
			assertEquals(listOf("WARN", "WARN", "WARN"), logs.events.map { it.level.toString() })
			assertTrue(logs.events.last().formattedMessage.startsWith("message.requeued teste attempts=3"))
			thrown
		}

		assertEquals(3, calls)
		assertEquals(listOf(1L, 3L), sleeps.map { it.seconds })
		assertTrue(failure.cause is DataAccessResourceFailureException)
	}

	@Test
	fun `without waits configured there is a single attempt per delivery`() {
		var calls = 0

		LogCapture.capturing(logger) {
			assertThrows<ImmediateRequeueAmqpException> {
				MessageRetry(emptyList()).run("teste") {
					calls++
					throw smtpDown()
				}
			}
		}

		assertEquals(1, calls)
	}

	@Test
	fun `a failure that retrying does not fix is an error with its stack trace and is rejected without requeue`() {
		var calls = 0
		val defect = IllegalStateException("defeito")

		val events = LogCapture.capturing(logger) { logs ->
			val thrown = assertThrows<AmqpRejectAndDontRequeueException> {
				retry.run("teste") {
					calls++
					throw defect
				}
			}
			assertSame(defect, thrown.cause)
			logs.events
		}

		assertEquals(1, calls)
		assertTrue(sleeps.isEmpty())
		val event = events.single()
		assertEquals("ERROR", event.level.toString())
		assertEquals(IllegalStateException::class.java.name, event.throwableProxy.className)
	}

	@Test
	fun `a mail authentication failure and a programming error in the transaction are not retried`() {
		LogCapture.capturing(logger) {
			assertThrows<AmqpRejectAndDontRequeueException> { retry.run("a") { throw MailAuthenticationException("recusado") } }
			assertThrows<AmqpRejectAndDontRequeueException> { retry.run("b") { throw IllegalTransactionStateException("uso") } }
			assertThrows<AmqpRejectAndDontRequeueException> { retry.run("c") { throw DuplicateKeyException("duplicada") } }
		}

		assertTrue(sleeps.isEmpty())
	}

	@Test
	fun `an interruption while waiting sends the message back to the queue and keeps the interrupt flag`() {
		val interrupting = MessageRetry(listOf(Duration.ofSeconds(1))) { throw InterruptedException("desligando") }

		LogCapture.capturing(logger) {
			assertThrows<ImmediateRequeueAmqpException> { interrupting.run("teste") { throw smtpDown() } }
		}

		assertTrue(Thread.interrupted())
	}
}
