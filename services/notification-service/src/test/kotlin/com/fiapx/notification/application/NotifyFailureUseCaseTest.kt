package com.fiapx.notification.application

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.domain.EmailSender
import com.fiapx.notification.domain.NotificationRepository
import com.fiapx.notification.support.IntegrationTest
import com.fiapx.notification.support.TestEvents
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * O caso de uso contra o PostgreSQL real (o repositório é o da aplicação); o envio é um registrador, porque aqui só interessa
 * o que foi pedido e o que ficou gravado. O SMTP de verdade entra no [com.fiapx.notification.infrastructure.NotificationFlowIT].
 */
class NotifyFailureUseCaseTest : IntegrationTest() {

	@Autowired
	private lateinit var repository: NotificationRepository

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val now = Instant.parse("2026-11-23T14:07:00Z")
	private val clock = Clock.fixed(now, ZoneOffset.UTC)

	private class RecordingSender(private val failure: RuntimeException? = null) : EmailSender {
		val sent = mutableListOf<EmailMessage>()
		override fun send(message: EmailMessage) {
			failure?.let { throw it }
			sent += message
		}
	}

	private fun useCase(sender: EmailSender) = NotifyFailureUseCase(repository, FailureEmailComposer(), sender, clock)

	private fun rows(videoId: UUID) = jdbc.sql("SELECT type, recipient, status, sent_at FROM notifications WHERE video_id = ?")
		.param(videoId).query { rs, _ -> listOf(rs.getString("type"), rs.getString("recipient"), rs.getString("status"), rs.getTimestamp("sent_at").toInstant()) }
		.list()

	@Test
	fun `a failure event sends the e-mail and records one SENT row`() {
		val sender = RecordingSender()
		val event = TestEvents.failed()

		useCase(sender).notify(event)

		assertEquals(listOf(FailureEmailComposer().compose(event)), sender.sent)
		assertEquals(listOf(listOf("PROCESSING_FAILED", event.userEmail, "SENT", now)), rows(event.videoId))
	}

	@Test
	fun `a second event for the same video sends nothing and keeps the single row`() {
		val sender = RecordingSender()
		val videoId = UUID.randomUUID()
		val email = "mesmo-usuario-${UUID.randomUUID()}@fiapx.test"
		val first = TestEvents.failed(videoId = videoId, userEmail = email, reason = "motivo do worker")
		val second = TestEvents.failed(videoId = videoId, userEmail = email, reason = "tentativas de processamento esgotadas")
		val useCase = useCase(sender)

		useCase.notify(first)
		useCase.notify(second)

		assertEquals(1, sender.sent.size)
		assertTrue("motivo do worker" in sender.sent.single().body)
		assertEquals(1, rows(videoId).size)
	}

	@Test
	fun `events for different videos are notified separately`() {
		val sender = RecordingSender()
		val email = "dois-videos-${UUID.randomUUID()}@fiapx.test"
		val useCase = useCase(sender)

		useCase.notify(TestEvents.failed(userEmail = email))
		useCase.notify(TestEvents.failed(userEmail = email))

		assertEquals(2, sender.sent.size)
	}

	@Test
	fun `a failed send leaves no row and the exception reaches the caller, so a later delivery can still notify`() {
		val event = TestEvents.failed()

		val failure = assertThrows<IllegalStateException> { useCase(RecordingSender(IllegalStateException("smtp fora"))).notify(event) }

		assertEquals("smtp fora", failure.message)
		assertTrue(rows(event.videoId).isEmpty())
		val later = RecordingSender()
		useCase(later).notify(event)
		assertEquals(1, later.sent.size)
		assertEquals(1, rows(event.videoId).size)
	}

	@Test
	fun `each outcome is reported to the metrics port, as sent, duplicate or failed`() {
		val results = mutableListOf<NotificationResult>()
		val metrics = object : NotificationMetrics {
			override fun notified(result: NotificationResult) {
				results += result
			}
		}
		val event = TestEvents.failed()
		fun useCase(sender: EmailSender) = NotifyFailureUseCase(repository, FailureEmailComposer(), sender, clock, metrics)

		assertThrows<IllegalStateException> { useCase(RecordingSender(IllegalStateException("smtp fora"))).notify(event) }
		useCase(RecordingSender()).notify(event)
		useCase(RecordingSender()).notify(event)

		assertEquals(listOf(NotificationResult.FAILED, NotificationResult.SENT, NotificationResult.DUPLICATE), results)
	}

	@Test
	fun `the table only accepts rows of sent e-mails, one per video and type`() {
		val videoId = UUID.randomUUID()
		fun insert(status: String, type: String = "PROCESSING_FAILED") = jdbc.sql(
			"INSERT INTO notifications (id, video_id, type, recipient, status, sent_at) VALUES (?, ?, ?, 'a@fiapx.test', ?, now())",
		).params(UUID.randomUUID(), videoId, type, status).update()

		assertThrows<org.springframework.dao.DataIntegrityViolationException> { insert("ERROR") }
		assertThrows<org.springframework.dao.DataIntegrityViolationException> { insert("SENT", "OUTRO") }
		insert("SENT")
		assertThrows<org.springframework.dao.DuplicateKeyException> { insert("SENT") }
	}
}
