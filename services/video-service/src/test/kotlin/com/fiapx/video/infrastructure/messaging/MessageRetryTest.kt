package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.support.LogCapture
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.DuplicateKeyException
import org.springframework.dao.QueryTimeoutException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.NoTransactionException
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.TransactionTimedOutException
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A política de falha dos consumidores: tentativas locais para o que é transitório, devolução à fila ao esgotar, rejeição para o resto. */
class MessageRetryTest {

	private val sleeps = mutableListOf<Duration>()
	private val retry = MessageRetry(5, Duration.ofSeconds(1), Duration.ofSeconds(10)) { sleeps += it }
	private val logger = MessageRetry::class.java.name

	@Test
	fun `a success returns the value without waiting`() {
		assertEquals("ok", retry.run("teste") { "ok" })
		assertTrue(sleeps.isEmpty())
	}

	@Test
	fun `a transient failure is retried with growing waits until it succeeds`() {
		var calls = 0

		val result = LogCapture.capturing(logger) {
			retry.run("teste") {
				calls++
				if (calls < 4) throw DataAccessResourceFailureException("banco fora") else "ok"
			}
		}

		assertEquals("ok", result)
		assertEquals(4, calls)
		assertEquals(listOf(1L, 2L, 4L), sleeps.map { it.seconds })
	}

	@Test
	fun `after 5 attempts the message goes back to the queue, never dropped, with waits from 1 s capped at 10 s`() {
		var calls = 0

		val failure = LogCapture.capturing(logger) {
			assertThrows<ImmediateRequeueAmqpException> {
				retry.run("teste") {
					calls++
					throw QueryTimeoutException("lento")
				}
			}
		}

		assertEquals(5, calls)
		assertEquals(listOf(1L, 2L, 4L, 8L), sleeps.map { it.seconds })
		assertTrue(failure.message!!.contains("teste"))
	}

	@Test
	fun `the wait never passes the maximum`() {
		val longer = MessageRetry(8, Duration.ofSeconds(1), Duration.ofSeconds(10)) { sleeps += it }

		LogCapture.capturing(logger) { assertThrows<ImmediateRequeueAmqpException> { longer.run("teste") { throw QueryTimeoutException("x") } } }

		assertEquals(listOf(1L, 2L, 4L, 8L, 10L, 10L, 10L), sleeps.map { it.seconds })
	}

	@Test
	fun `a transient cause buried in a transaction failure is still transient`() {
		var calls = 0

		LogCapture.capturing(logger) {
			assertThrows<ImmediateRequeueAmqpException> {
				retry.run("teste") {
					calls++
					throw CannotCreateTransactionException("sem conexão", java.sql.SQLTransientConnectionException("fora"))
				}
			}
		}

		assertEquals(5, calls)
	}

	@Test
	fun `a failure that repeating cannot fix is rejected at once, without requeue, and logged as an error`() {
		var calls = 0

		val (failure, events) = LogCapture.capturing(logger) { logs ->
			assertThrows<AmqpRejectAndDontRequeueException> {
				retry.run("teste") {
					calls++
					throw DuplicateKeyException("violação")
				}
			} to logs.events
		}

		assertEquals(1, calls)
		assertTrue(sleeps.isEmpty())
		assertEquals("ERROR", events.single().level.toString())
		assertTrue(failure.message!!.contains("teste"))
	}

	@Test
	fun `an interruption while waiting puts the message back and keeps the interrupt flag`() {
		val interrupting = MessageRetry(5, Duration.ofSeconds(1), Duration.ofSeconds(10)) { throw InterruptedException() }

		try {
			LogCapture.capturing(logger) {
				assertThrows<ImmediateRequeueAmqpException> { interrupting.run("teste") { throw QueryTimeoutException("x") } }
			}
			assertTrue(Thread.currentThread().isInterrupted)
		} finally {
			Thread.interrupted()
		}
	}

	@Test
	fun `a programming error in the transaction use is rejected at once, it never fixes itself`() {
		for (error in listOf(IllegalTransactionStateException("sem transação"), NoTransactionException("nenhuma"))) {
			var calls = 0

			LogCapture.capturing(logger) {
				assertThrows<AmqpRejectAndDontRequeueException>(error.javaClass.simpleName) {
					retry.run("teste") {
						calls++
						throw error
					}
				}
			}

			assertEquals(1, calls, error.javaClass.simpleName)
		}
	}

	@Test
	fun `the transaction failures that a later attempt can fix are retried`() {
		for (error in listOf(TransactionSystemException("commit falhou"), TransactionTimedOutException("tempo"))) {
			var calls = 0

			LogCapture.capturing(logger) {
				assertThrows<ImmediateRequeueAmqpException>(error.javaClass.simpleName) {
					retry.run("teste") {
						calls++
						throw error
					}
				}
			}

			assertEquals(5, calls, error.javaClass.simpleName)
		}
	}
}
