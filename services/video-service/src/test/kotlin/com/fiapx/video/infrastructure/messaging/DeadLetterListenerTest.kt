package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.OutboxRelay
import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.Eventually
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.TestHooks
import com.fiapx.video.support.TestInfrastructure
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * O consumidor de `video.process.dlq`: a mensagem é o `video.uploaded` original, entregue pela exchange de mensagens
 * mortas com a chave `video.process.dlq`, como a topologia faz. O vídeo vira FAILED e o evento de falha sai pelo outbox.
 */
class DeadLetterListenerTest : IntegrationTest() {

	@Autowired
	private lateinit var repository: VideoRepository

	@Autowired
	private lateinit var relay: OutboxRelay

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val rabbit get() = TestInfrastructure.rabbit
	private val listenerLogger = DeadLetterListener::class.java.name
	private val statusLogger = StatusEventsListener::class.java.name
	private val retryLogger = MessageRetry::class.java.name

	@BeforeEach
	fun cleanState() {
		// Linhas pendentes de outros testes não podem ser publicadas aqui, nem sobrar mensagem na fila.
		jdbc.sql("UPDATE outbox SET published_at = now() WHERE published_at IS NULL").update()
		rabbit.purge("video.notification")
	}

	@AfterEach
	fun resetHooks() = TestHooks.reset()

	private fun seed(): Video {
		val video = TestVideos.video(createdAt = Instant.parse("2026-11-23T14:05:12Z"), filename = "aula-final.mp4")
		repository.addQueued(video, TestVideos.uploaded(video))
		return video
	}

	private fun stored(video: Video): Video = checkNotNull(repository.findByIdAndOwner(video.id, video.userId))

	private fun outboxRows(video: Video) = jdbc.sql("SELECT routing_key FROM outbox WHERE payload ->> 'videoId' = ? ORDER BY created_at")
		.param(video.id.toString()).query(String::class.java).list()

	private fun uploadedPayload(video: Video) = json.writeValueAsString(
		mapOf(
			"eventId" to UUID.randomUUID().toString(), "occurredAt" to "2026-11-23T14:05:12.481Z", "videoId" to video.id.toString(),
			"userId" to video.userId.toString(), "userEmail" to video.userEmail, "originalFilename" to video.originalFilename,
			"storageKey" to video.storageKey,
		),
	)

	private val deadLetterHeaders = mapOf(
		"x-death" to listOf(
			mapOf("queue" to "video.process", "reason" to "delivery_limit", "count" to 1, "exchange" to "fiapx.video", "routing-keys" to listOf("video.uploaded")),
		),
	)

	private fun deadLetter(payload: String, headers: Map<String, Any> = deadLetterHeaders) =
		check(rabbit.publish("fiapx.video.dlx", "video.process.dlq", payload, headers)) { "a DLQ não recebeu" }

	private fun awaitDrained() = Eventually.await("a fila de mensagens mortas deveria esvaziar") { rabbit.depth("video.process.dlq") == 0 }

	@Test
	fun `a dead lettered upload leaves the video FAILED with the exhausted reason and a failed outbox row with the user email`() {
		val video = seed()

		deadLetter(uploadedPayload(video))

		Eventually.await("o vídeo deveria virar FAILED") { stored(video).status == VideoStatus.FAILED }
		assertEquals("tentativas de processamento esgotadas", stored(video).errorMessage)
		assertEquals(listOf("video.uploaded", "video.processing.failed"), outboxRows(video))
		val payload = jdbc.sql("SELECT payload::text FROM outbox WHERE routing_key = 'video.processing.failed' AND payload ->> 'videoId' = ?")
			.param(video.id.toString()).query(String::class.java).single().let(json::readTree)
		assertEquals(video.userEmail, payload["userEmail"].stringValue())
		assertEquals(video.userId.toString(), payload["userId"].stringValue())
		assertEquals("aula-final.mp4", payload["originalFilename"].stringValue())
		assertEquals("tentativas de processamento esgotadas", payload["reason"].stringValue())
	}

	@Test
	fun `a video already COMPLETED is left alone and nothing is published`() {
		val video = seed()
		repository.applyTransition(video.id, StatusTransition.Completed("outputs/${video.id}/frames.zip", 3), Instant.parse("2026-11-23T14:06:00Z"))
		val before = stored(video)

		deadLetter(uploadedPayload(video))
		awaitDrained()
		Thread.sleep(300)

		assertEquals(before, stored(video))
		assertEquals(listOf("video.uploaded"), outboxRows(video))
	}

	@Test
	fun `a video already FAILED by the worker keeps its own reason and gets no second failed event`() {
		val video = seed()
		repository.applyTransition(video.id, StatusTransition.Failed("O arquivo enviado não é um vídeo válido."), Instant.parse("2026-11-23T14:06:00Z"))

		deadLetter(uploadedPayload(video))
		awaitDrained()
		Thread.sleep(300)

		assertEquals("O arquivo enviado não é um vídeo válido.", stored(video).errorMessage)
		assertEquals(listOf("video.uploaded"), outboxRows(video))
	}

	@Test
	fun `the same dead letter delivered twice produces a single failed event`() {
		val video = seed()
		val payload = uploadedPayload(video)

		deadLetter(payload)
		deadLetter(payload)

		Eventually.await("o vídeo deveria virar FAILED") { stored(video).status == VideoStatus.FAILED }
		awaitDrained()
		Thread.sleep(300)
		assertEquals(listOf("video.uploaded", "video.processing.failed"), outboxRows(video))
	}

	@Test
	fun `an unknown video id is logged and discarded without a loop`() {
		val unknown = TestVideos.video()

		val events = LogCapture.capturing(listenerLogger) { logs ->
			deadLetter(uploadedPayload(unknown))
			Eventually.await("o aviso deveria aparecer") { logs.events.isNotEmpty() }
			Thread.sleep(500)
			logs.events
		}

		assertEquals(1, events.size)
		assertEquals("WARN", events.single().level.toString())
		assertTrue(events.single().formattedMessage.contains(unknown.id.toString()))
		assertEquals(0, rabbit.depth("video.process.dlq"))
	}

	@Test
	fun `an unreadable body, as a message rejected by the worker can be, is logged and discarded without a loop`() {
		val rejectedHeaders = mapOf("x-death" to listOf(mapOf("queue" to "video.process", "reason" to "rejected", "count" to 1)))
		for (body in listOf("isto não é json", "{}", """{"videoId":"nao-e-uuid"}""")) {
			val events = LogCapture.capturing(listenerLogger) { logs ->
				deadLetter(body, rejectedHeaders)
				Eventually.await("o erro deveria aparecer") { logs.events.isNotEmpty() }
				Thread.sleep(300)
				logs.events
			}

			assertEquals(1, events.size, body)
			assertEquals("ERROR", events.single().level.toString(), body)
			assertTrue(events.single().formattedMessage.contains("rejected"), "o motivo do x-death entra no log: ${events.single().formattedMessage}")
			assertEquals(0, rabbit.depth("video.process.dlq"), body)
		}
	}

	@Test
	fun `a database that is down is retried and the dead letter is not lost`() {
		val video = seed()
		TestHooks.transitionFailures.set(7)

		LogCapture.capturing(listenerLogger, retryLogger) {
			deadLetter(uploadedPayload(video))
			Eventually.await("o vídeo deveria virar FAILED") { stored(video).status == VideoStatus.FAILED }
		}

		assertTrue(TestHooks.transitionCalls.get() >= 8)
		assertEquals(listOf("video.uploaded", "video.processing.failed"), outboxRows(video))
	}

	@Test
	fun `end to end the dead letter reaches video notification with the user email, and the echo on video status is harmless`() {
		val video = seed()

		deadLetter(uploadedPayload(video))
		Eventually.await("o vídeo deveria virar FAILED") { stored(video).status == VideoStatus.FAILED }
		val failedAt = stored(video).updatedAt
		val published = LogCapture.capturing(statusLogger) { logs ->
			val count = relay.publishPending()
			// O próprio evento volta por video.status; a transição é ignorada, sem problema registrado.
			Eventually.await("o eco deveria ser tratado") { logs.events.isNotEmpty() }
			assertTrue(logs.events.none { it.level.toString() == "WARN" || it.level.toString() == "ERROR" }, logs.events.toString())
			count
		}

		assertEquals(2, published, "o video.uploaded do envio e o video.processing.failed")
		val notification = rabbit.awaitMessages("video.notification", 1).single()
		assertEquals("video.processing.failed", notification["routing_key"].stringValue())
		val payload = json.readTree(notification["payload"].stringValue())
		assertEquals(video.id.toString(), payload["videoId"].stringValue())
		assertEquals(video.userEmail, payload["userEmail"].stringValue())
		assertEquals("tentativas de processamento esgotadas", payload["reason"].stringValue())
		assertEquals(VideoStatus.FAILED, stored(video).status)
		assertEquals(failedAt, stored(video).updatedAt)
	}
}
