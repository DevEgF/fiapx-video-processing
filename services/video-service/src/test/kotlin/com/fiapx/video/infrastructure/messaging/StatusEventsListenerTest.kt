package com.fiapx.video.infrastructure.messaging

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
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * O consumidor de `video.status` contra o RabbitMQ (topologia canônica), o PostgreSQL e o contexto reais: os eventos
 * são publicados em `fiapx.video` com as chaves de roteamento de verdade, como o worker faz.
 */
class StatusEventsListenerTest : IntegrationTest() {

	@Autowired
	private lateinit var repository: VideoRepository

	private val rabbit get() = TestInfrastructure.rabbit
	private val listenerLogger = StatusEventsListener::class.java.name
	private val retryLogger = MessageRetry::class.java.name

	@AfterEach
	fun resetHooks() = TestHooks.reset()

	private fun seed(): Video {
		val video = TestVideos.video(createdAt = Instant.parse("2026-11-23T14:05:12Z"))
		repository.addQueued(video, TestVideos.uploaded(video))
		return video
	}

	private fun stored(video: Video): Video = checkNotNull(repository.findByIdAndOwner(video.id, video.userId))

	private fun awaitStatus(video: Video, status: VideoStatus) =
		Eventually.await("o vídeo ${video.id} deveria chegar a $status, está ${stored(video).status}") { stored(video).status == status }

	private fun envelope(videoId: UUID) = mapOf(
		"eventId" to UUID.randomUUID().toString(),
		"occurredAt" to "2026-11-23T14:05:14.102Z",
		"videoId" to videoId.toString(),
	)

	private fun publish(key: String, fields: Map<String, Any?>) = check(rabbit.publish("fiapx.video", key, json.writeValueAsString(fields))) { "sem rota para $key" }

	private fun started(video: Video) = publish("video.processing.started", envelope(video.id))

	private fun completed(video: Video, frameCount: Int = 3, zipKey: String = "outputs/${video.id}/frames.zip") = publish(
		"video.processing.completed",
		envelope(video.id) + mapOf(
			"userId" to video.userId.toString(), "userEmail" to video.userEmail, "originalFilename" to video.originalFilename,
			"zipKey" to zipKey, "frameCount" to frameCount, "zipSizeBytes" to 1234, "durationMs" to 800,
		),
	)

	private fun failed(video: Video, reason: String) = publish(
		"video.processing.failed",
		envelope(video.id) + mapOf(
			"userId" to video.userId.toString(), "userEmail" to video.userEmail, "originalFilename" to video.originalFilename, "reason" to reason,
		),
	)

	@Test
	fun `started moves the video to PROCESSING`() {
		val video = seed()

		started(video)

		awaitStatus(video, VideoStatus.PROCESSING)
	}

	@Test
	fun `completed records the zip key and the frame count`() {
		val video = seed()

		completed(video, frameCount = 3)

		awaitStatus(video, VideoStatus.COMPLETED)
		assertEquals("outputs/${video.id}/frames.zip", stored(video).zipKey)
		assertEquals(3, stored(video).frameCount)
	}

	@Test
	fun `failed records the reason cut at 500 characters`() {
		val video = seed()

		failed(video, "motivo ".repeat(200))

		awaitStatus(video, VideoStatus.FAILED)
		assertEquals(("motivo ".repeat(200)).take(500), stored(video).errorMessage)
	}

	@Test
	fun `an event for an unknown video is logged as a warning and discarded, not requeued`() {
		val unknown = TestVideos.video()

		val events = LogCapture.capturing(listenerLogger) { logs ->
			started(unknown)
			Eventually.await("o aviso deveria aparecer") { logs.events.isNotEmpty() }
			Thread.sleep(500) // se a mensagem voltasse à fila, o aviso se repetiria
			logs.events
		}

		assertEquals(1, events.size)
		assertEquals("WARN", events.single().level.toString())
		assertTrue(events.single().formattedMessage.contains(unknown.id.toString()))
		assertEquals(0, rabbit.depth("video.status"))
	}

	@Test
	fun `a malformed payload is logged as an error and rejected without requeue`() {
		val events = LogCapture.capturing(listenerLogger) { logs ->
			check(rabbit.publish("fiapx.video", "video.processing.completed", "isto não é json"))
			Eventually.await("o erro deveria aparecer") { logs.events.isNotEmpty() }
			Thread.sleep(500)
			logs.events
		}

		assertEquals(1, events.size)
		assertEquals("ERROR", events.single().level.toString())
		assertEquals(0, rabbit.depth("video.status"))
	}

	@Test
	fun `a payload without the fields of its event is malformed too`() {
		val events = LogCapture.capturing(listenerLogger) { logs ->
			publish("video.processing.completed", envelope(UUID.randomUUID())) // sem zipKey e frameCount
			Eventually.await("o erro deveria aparecer") { logs.events.isNotEmpty() }
			Thread.sleep(500)
			logs.events
		}

		assertEquals("ERROR", events.single().level.toString())
		assertEquals(0, rabbit.depth("video.status"))
	}

	@Test
	fun `an unexpected routing key that the queue still receives is logged as an error and rejected`() {
		val events = LogCapture.capturing(listenerLogger) { logs ->
			publish("video.processing.weird", envelope(UUID.randomUUID()))
			Eventually.await("o erro deveria aparecer") { logs.events.isNotEmpty() }
			Thread.sleep(500)
			logs.events
		}

		assertEquals(1, events.size)
		assertEquals("ERROR", events.single().level.toString())
		assertEquals(0, rabbit.depth("video.status"))
	}

	@Test
	fun `the same completed delivered twice leaves one final state and the first result`() {
		val video = seed()

		completed(video, frameCount = 3)
		completed(video, frameCount = 3)
		completed(video, frameCount = 9) // um segundo resultado diferente também é ignorado

		awaitStatus(video, VideoStatus.COMPLETED)
		Eventually.await("as três mensagens deveriam ser consumidas") { rabbit.depth("video.status") == 0 }
		Thread.sleep(300)
		assertEquals(VideoStatus.COMPLETED, stored(video).status)
		assertEquals(3, stored(video).frameCount)
	}

	@Test
	fun `started arriving after completed does not move the video back`() {
		val video = seed()
		completed(video)
		awaitStatus(video, VideoStatus.COMPLETED)
		val before = stored(video)

		started(video)
		failed(video, "atrasado")
		Eventually.await("as mensagens deveriam ser consumidas") { rabbit.depth("video.status") == 0 }
		Thread.sleep(300)

		assertEquals(before, stored(video))
	}

	@Test
	fun `the failed event published by this service itself comes back and is ignored without a warning`() {
		val video = seed()
		repository.failWithNotification(video.id, "tentativas de processamento esgotadas", UUID.randomUUID(), Instant.parse("2026-11-23T14:10:00Z"))
		val before = stored(video)

		val events = LogCapture.capturing(listenerLogger, retryLogger) { logs ->
			failed(video, "tentativas de processamento esgotadas")
			Eventually.await("a mensagem deveria ser tratada e ignorada") { logs.events.isNotEmpty() }
			logs.events
		}

		assertTrue(events.none { it.level.toString() == "WARN" || it.level.toString() == "ERROR" }, events.toString())
		assertEquals(before, stored(video))
	}

	@Test
	fun `a database that is down is retried locally and the message is never dropped`() {
		val video = seed()
		// 5 tentativas na primeira entrega, a mensagem volta à fila, e a segunda entrega falha mais 2 vezes antes de passar.
		TestHooks.transitionFailures.set(7)

		val events = LogCapture.capturing(listenerLogger, retryLogger) { logs ->
			completed(video)
			awaitStatus(video, VideoStatus.COMPLETED)
			logs.events
		}

		assertTrue(TestHooks.transitionCalls.get() >= 8, "chamadas: ${TestHooks.transitionCalls.get()}")
		assertEquals(3, stored(video).frameCount)
		assertTrue(events.any { it.level.toString() == "WARN" })
		Eventually.await("a fila deveria esvaziar") { rabbit.depth("video.status") == 0 }
	}

	@Test
	fun `a long database outage never costs the event, even past 21 returns to the queue`() {
		val video = seed()
		// 25 ciclos de 5 tentativas locais e volta à fila: bem além das 21 entregas do limite padrão de uma fila quorum.
		TestHooks.transitionFailures.set(5 * 25 + 2)

		LogCapture.capturing(listenerLogger, retryLogger) {
			completed(video)
			Eventually.await("o evento deveria ser aplicado quando a falha acabasse", timeoutMillis = 120_000) {
				stored(video).status == VideoStatus.COMPLETED
			}
		}

		assertTrue(TestHooks.transitionCalls.get() > 5 * 22)
		assertEquals(3, stored(video).frameCount)
	}

	@Test
	fun `a failure that is not transient rejects the message instead of looping it`() {
		val video = seed()
		TestHooks.transitionFailure.set { IllegalStateException("defeito inesperado") }
		TestHooks.transitionFailures.set(1)

		val events = LogCapture.capturing(listenerLogger, retryLogger) { logs ->
			started(video)
			Eventually.await("o erro deveria aparecer") { logs.events.any { it.level.toString() == "ERROR" } }
			Thread.sleep(500)
			logs.events
		}

		assertEquals(1, events.count { it.level.toString() == "ERROR" })
		assertEquals(1, TestHooks.transitionCalls.get(), "sem tentativas repetidas nem reentrega")
		assertEquals(VideoStatus.QUEUED, stored(video).status)
		assertEquals(0, rabbit.depth("video.status"))
		assertNull(stored(video).zipKey)
	}

	@Test
	fun `the full sequence started then completed ends COMPLETED`() {
		val video = seed()

		started(video)
		awaitStatus(video, VideoStatus.PROCESSING)
		completed(video, frameCount = 4)

		awaitStatus(video, VideoStatus.COMPLETED)
		assertEquals(4, stored(video).frameCount)
	}
}
