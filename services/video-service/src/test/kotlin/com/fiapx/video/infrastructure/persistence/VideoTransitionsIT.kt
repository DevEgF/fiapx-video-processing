package com.fiapx.video.infrastructure.persistence

import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.TransitionResult
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * As transições de estado contra o PostgreSQL real. As duas réplicas do serviço tratam `video.status` ao mesmo
 * tempo, então a regra tem de valer no banco (atualização condicional ao estado de origem), não numa leitura
 * seguida de gravação.
 */
class VideoTransitionsIT : IntegrationTest() {

	@Autowired
	private lateinit var repository: VideoRepository

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val t0 = Instant.parse("2026-11-23T14:05:12.000Z")
	private val t1 = t0.plusSeconds(10)
	private val t2 = t0.plusSeconds(20)

	private fun seed(): UUID {
		val video = TestVideos.video(createdAt = t0)
		repository.addQueued(video, TestVideos.uploaded(video))
		return video.id
	}

	private fun find(id: UUID) = jdbc.sql("SELECT user_id FROM videos WHERE id = ?").param(id).query(UUID::class.java).single().let { owner ->
		checkNotNull(repository.findByIdAndOwner(id, owner))
	}

	private fun outboxRows(videoId: UUID) = jdbc.sql("SELECT routing_key FROM outbox WHERE payload ->> 'videoId' = ? ORDER BY created_at")
		.param(videoId.toString()).query(String::class.java).list()

	@Test
	fun `started moves QUEUED to PROCESSING and stamps updated_at`() {
		val id = seed()

		assertEquals(TransitionResult.APPLIED, repository.applyTransition(id, StatusTransition.Started, t1))

		assertEquals(VideoStatus.PROCESSING, find(id).status)
		assertEquals(t1, find(id).updatedAt)
	}

	@Test
	fun `completed stores the zip key and the frame count, straight from QUEUED too`() {
		val id = seed()

		assertEquals(TransitionResult.APPLIED, repository.applyTransition(id, StatusTransition.Completed("outputs/$id/frames.zip", 128), t1))

		val video = find(id)
		assertEquals(VideoStatus.COMPLETED, video.status)
		assertEquals("outputs/$id/frames.zip", video.zipKey)
		assertEquals(128, video.frameCount)
	}

	@Test
	fun `failed stores the reason cut at 500 characters`() {
		val id = seed()

		assertEquals(TransitionResult.APPLIED, repository.applyTransition(id, StatusTransition.Failed("x".repeat(900)), t1))

		assertEquals(VideoStatus.FAILED, find(id).status)
		assertEquals("x".repeat(500), find(id).errorMessage)
	}

	@Test
	fun `a late started after COMPLETED is ignored, changes nothing and does not touch updated_at`() {
		val id = seed()
		repository.applyTransition(id, StatusTransition.Completed("outputs/$id/frames.zip", 3), t1)

		assertEquals(TransitionResult.IGNORED, repository.applyTransition(id, StatusTransition.Started, t2))
		assertEquals(TransitionResult.IGNORED, repository.applyTransition(id, StatusTransition.Failed("tarde"), t2))
		assertEquals(TransitionResult.IGNORED, repository.applyTransition(id, StatusTransition.Completed("outro", 9), t2))

		val video = find(id)
		assertEquals(VideoStatus.COMPLETED, video.status)
		assertEquals("outputs/$id/frames.zip", video.zipKey)
		assertEquals(3, video.frameCount)
		assertNull(video.errorMessage)
		assertEquals(t1, video.updatedAt)
	}

	@Test
	fun `a repeated started does not change updated_at`() {
		val id = seed()
		repository.applyTransition(id, StatusTransition.Started, t1)

		assertEquals(TransitionResult.IGNORED, repository.applyTransition(id, StatusTransition.Started, t2))

		assertEquals(t1, find(id).updatedAt)
	}

	@Test
	fun `an unknown video is reported as NOT_FOUND, not as ignored`() {
		assertEquals(TransitionResult.NOT_FOUND, repository.applyTransition(UUID.randomUUID(), StatusTransition.Started, t1))
	}

	@Test
	fun `completed and started applied in parallel, many times, always end COMPLETED with the zip and the frame count kept`() {
		val executor = Executors.newFixedThreadPool(2)
		try {
			repeat(200) { round ->
				val id = seed()
				val barrier = CyclicBarrier(2)
				val completed = executor.submit<TransitionResult> {
					barrier.await(30, TimeUnit.SECONDS)
					repository.applyTransition(id, StatusTransition.Completed("outputs/$id/frames.zip", round + 1), t2)
				}
				val started = executor.submit<TransitionResult> {
					barrier.await(30, TimeUnit.SECONDS)
					repository.applyTransition(id, StatusTransition.Started, t1)
				}

				assertEquals(TransitionResult.APPLIED, completed.get(30, TimeUnit.SECONDS), "completed sempre vale, de QUEUED ou de PROCESSING")
				started.get(30, TimeUnit.SECONDS)
				val video = find(id)
				assertEquals(VideoStatus.COMPLETED, video.status, "rodada $round")
				assertEquals("outputs/$id/frames.zip", video.zipKey, "rodada $round")
				assertEquals(round + 1, video.frameCount, "rodada $round")
			}
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun `two replicas applying the same completed and a failed at once end in exactly one final state`() {
		val executor = Executors.newFixedThreadPool(3)
		try {
			repeat(100) { round ->
				val id = seed()
				val barrier = CyclicBarrier(3)
				val results = listOf(
					StatusTransition.Completed("outputs/$id/frames.zip", 4),
					StatusTransition.Completed("outputs/$id/frames.zip", 4),
					StatusTransition.Failed("falha concorrente"),
				).map { transition ->
					executor.submit<TransitionResult> {
						barrier.await(30, TimeUnit.SECONDS)
						repository.applyTransition(id, transition, t1)
					}
				}.map { it.get(30, TimeUnit.SECONDS) }

				assertEquals(1, results.count { it == TransitionResult.APPLIED }, "rodada $round: $results")
				val video = find(id)
				if (video.status == VideoStatus.COMPLETED) {
					assertEquals(4, video.frameCount)
					assertNull(video.errorMessage)
				} else {
					assertEquals(VideoStatus.FAILED, video.status)
					assertNull(video.zipKey)
					assertNull(video.frameCount)
				}
			}
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun `failing a queued video writes the FAILED status and the failed outbox row, with the owner data read from the database`() {
		val video = TestVideos.video(createdAt = t0, filename = "aula-final.mp4")
		repository.addQueued(video, TestVideos.uploaded(video))
		val eventId = UUID.randomUUID()

		assertEquals(TransitionResult.APPLIED, repository.failWithNotification(video.id, "tentativas de processamento esgotadas", eventId, t1))

		val stored = find(video.id)
		assertEquals(VideoStatus.FAILED, stored.status)
		assertEquals("tentativas de processamento esgotadas", stored.errorMessage)
		assertEquals(t1, stored.updatedAt)
		val row = jdbc.sql("SELECT routing_key, payload::text, published_at FROM outbox WHERE id = ?").param(eventId)
			.query { rs, _ -> Triple(rs.getString(1), rs.getString(2), rs.getTimestamp(3)) }.single()
		assertEquals("video.processing.failed", row.first)
		assertNull(row.third)
		val payload = json.readTree(row.second)
		assertEquals(eventId.toString(), payload["eventId"].stringValue())
		assertEquals(video.id.toString(), payload["videoId"].stringValue())
		assertEquals(video.userId.toString(), payload["userId"].stringValue())
		assertEquals(video.userEmail, payload["userEmail"].stringValue())
		assertEquals("aula-final.mp4", payload["originalFilename"].stringValue())
		assertEquals("tentativas de processamento esgotadas", payload["reason"].stringValue())
	}

	@Test
	fun `failing a video already in a final state changes nothing and writes no outbox row`() {
		val completed = seed()
		repository.applyTransition(completed, StatusTransition.Completed("outputs/$completed/frames.zip", 3), t1)
		val failed = seed()
		repository.applyTransition(failed, StatusTransition.Failed("motivo do worker"), t1)

		assertEquals(TransitionResult.IGNORED, repository.failWithNotification(completed, "esgotadas", UUID.randomUUID(), t2))
		assertEquals(TransitionResult.IGNORED, repository.failWithNotification(failed, "esgotadas", UUID.randomUUID(), t2))

		assertEquals(VideoStatus.COMPLETED, find(completed).status)
		assertEquals("motivo do worker", find(failed).errorMessage)
		assertEquals(listOf("video.uploaded"), outboxRows(completed))
		assertEquals(listOf("video.uploaded"), outboxRows(failed))
	}

	@Test
	fun `failing the same video twice writes a single failed event`() {
		val id = seed()

		assertEquals(TransitionResult.APPLIED, repository.failWithNotification(id, "esgotadas", UUID.randomUUID(), t1))
		assertEquals(TransitionResult.IGNORED, repository.failWithNotification(id, "esgotadas", UUID.randomUUID(), t2))

		assertEquals(listOf("video.uploaded", "video.processing.failed"), outboxRows(id))
		assertEquals(t1, find(id).updatedAt)
	}

	@Test
	fun `failing an unknown video is NOT_FOUND and writes nothing`() {
		val eventId = UUID.randomUUID()

		assertEquals(TransitionResult.NOT_FOUND, repository.failWithNotification(UUID.randomUUID(), "esgotadas", eventId, t1))

		assertEquals(0, jdbc.sql("SELECT count(*) FROM outbox WHERE id = ?").param(eventId).query(Int::class.java).single())
	}

	@Test
	fun `when the outbox insert fails the status change is rolled back in the same transaction`() {
		val video = TestVideos.video(createdAt = t0)
		val uploaded = TestVideos.uploaded(video)
		repository.addQueued(video, uploaded)

		assertThrows<DataAccessException> {
			// O id do evento já existe no outbox (o do próprio video.uploaded): a segunda gravação da transação falha.
			repository.failWithNotification(video.id, "esgotadas", uploaded.eventId, t1)
		}

		val stored = find(video.id)
		assertEquals(VideoStatus.QUEUED, stored.status, "sem o evento, o vídeo não pode ter virado FAILED")
		assertNull(stored.errorMessage)
		assertEquals(t0, stored.updatedAt)
		assertNotNull(stored)
	}
}
