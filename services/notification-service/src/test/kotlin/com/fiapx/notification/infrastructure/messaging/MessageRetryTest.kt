package com.fiapx.notification.infrastructure.messaging

import ch.qos.logback.classic.spi.ThrowableProxyUtil
import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.infrastructure.mail.SmtpEmailSender
import com.fiapx.notification.support.LogCapture
import com.fiapx.notification.support.StubSmtpServer
import org.springframework.mail.javamail.JavaMailSenderImpl
import kotlin.test.assertFalse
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
		assertTrue("DataAccessResourceFailureException: banco fora" in failure.cause.toString())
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
			assertEquals(defect.toString(), thrown.cause.toString())
			assertSame(defect.stackTrace.first(), thrown.cause!!.stackTrace.first())
			logs.events
		}

		assertEquals(1, calls)
		assertTrue(sleeps.isEmpty())
		val event = events.single()
		assertEquals("ERROR", event.level.toString())
		assertEquals(defect.toString(), event.throwableProxy.message)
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
	fun `a refused recipient never puts the address in the log or in the exceptions that carry the failure`() {
		val address = "destinatario.secreto@fiapx.test"
		StubSmtpServer("220 stub", { "550 5.1.1 <$it>: Recipient address rejected: User unknown" }).use { server ->
			val sender = SmtpEmailSender(JavaMailSenderImpl().apply { host = "127.0.0.1"; port = server.port }, "nao-responda@fiapx.local")

			LogCapture.capturing(logger) { logs ->
				val thrown = assertThrows<AmqpRejectAndDontRequeueException> {
					retry.run("teste") { sender.send(EmailMessage(address, "assunto", "corpo")) }
				}

				val everything = logs.events.joinToString("\n") {
					it.formattedMessage + "\n" + ThrowableProxyUtil.asString(it.throwableProxy)
				} + "\n" + generateSequence<Throwable>(thrown) { it.cause }.joinToString("\n") { it.toString() }
				assertTrue(logs.events.any { it.level.toString() == "ERROR" && it.throwableProxy != null })
				assertFalse(address in everything, everything)
				assertFalse("destinatario" in everything, everything)
			}
		}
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
