package com.fiapx.video.infrastructure.persistence

import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoUploaded
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** O adaptador do repositório contra o PostgreSQL real: gravação atômica do vídeo com o outbox, e a listagem. */
class VideoRepositoryIT : IntegrationTest() {

	@Autowired
	private lateinit var repository: VideoRepository

	@Autowired
	private lateinit var jdbc: JdbcClient

	private fun videoCount(id: UUID) = jdbc.sql("SELECT count(*) FROM videos WHERE id = ?").param(id).query(Int::class.java).single()

	private fun outboxCount(id: UUID) = jdbc.sql("SELECT count(*) FROM outbox WHERE id = ?").param(id).query(Int::class.java).single()

	private fun outboxForVideo(videoId: UUID) =
		jdbc.sql("SELECT count(*) FROM outbox WHERE payload ->> 'videoId' = ?").param(videoId.toString()).query(Int::class.java).single()

	@Test
	fun `saves the QUEUED video and a pending video uploaded outbox row together`() {
		val video = TestVideos.video(createdAt = Instant.parse("2026-11-23T14:05:12.481Z"))
		val event = TestVideos.uploaded(video)

		repository.addQueued(video, event)

		assertEquals(video, repository.findByIdAndOwner(video.id, video.userId))
		val row = jdbc.sql("SELECT routing_key, payload::text AS payload, created_at, published_at FROM outbox WHERE id = ?")
			.param(event.eventId)
			.query { rs, _ -> listOf(rs.getString("routing_key"), rs.getString("payload"), rs.getTimestamp("created_at"), rs.getTimestamp("published_at")) }
			.single()
		assertEquals("video.uploaded", row[0])
		assertNull(row[3], "published_at começa nulo")
		assertNotNull(row[2])
		val payload = json.readTree(row[1] as String)
		assertEquals(video.id.toString(), payload["videoId"].stringValue())
		assertEquals(video.storageKey, payload["storageKey"].stringValue())
		assertEquals(event.eventId.toString(), payload["eventId"].stringValue())
	}

	@Test
	fun `when the outbox insert fails the video insert is rolled back too`() {
		val existing = TestVideos.video()
		val existingEvent = TestVideos.uploaded(existing)
		repository.addQueued(existing, existingEvent)
		val video = TestVideos.video()

		assertThrows<DataAccessException> {
			// O id do evento já existe no outbox: a segunda inserção da transação falha.
			repository.addQueued(video, TestVideos.uploaded(video, eventId = existingEvent.eventId))
		}

		assertEquals(0, videoCount(video.id), "o vídeo não pode ficar sem o evento")
		assertEquals(0, outboxForVideo(video.id))
	}

	@Test
	fun `when the video insert fails no outbox row is left behind`() {
		val video = TestVideos.video()
		repository.addQueued(video, TestVideos.uploaded(video))
		val duplicate = TestVideos.uploaded(video)

		assertThrows<DataAccessException> { repository.addQueued(video, duplicate) }

		assertEquals(0, outboxCount(duplicate.eventId), "evento sem vídeo não pode existir")
		assertEquals(1, outboxForVideo(video.id))
	}

	@Test
	fun `a database failure on a too long email leaves neither video nor outbox row`() {
		val video = TestVideos.video(email = "a".repeat(300) + "@fiapx.test")

		assertThrows<DataAccessException> { repository.addQueued(video, TestVideos.uploaded(video)) }

		assertEquals(0, videoCount(video.id))
		assertEquals(0, outboxForVideo(video.id))
	}

	@Test
	fun `lists only the owner videos, newest first, ties broken by id`() {
		val owner = UUID.randomUUID()
		val other = UUID.randomUUID()
		val sameTime = Instant.parse("2026-11-23T12:00:00Z")
		val lowId = TestVideos.video(owner, UUID.fromString("00000000-0000-0000-0000-000000000001"), createdAt = sameTime)
		val highId = TestVideos.video(owner, UUID.fromString("00000000-0000-0000-0000-000000000002"), createdAt = sameTime)
		val newest = TestVideos.video(owner, createdAt = Instant.parse("2026-11-23T13:00:00Z"))
		val oldest = TestVideos.video(owner, createdAt = Instant.parse("2026-11-23T10:00:00Z"))
		val foreign = TestVideos.video(other, createdAt = Instant.parse("2026-11-23T14:00:00Z"))
		listOf(oldest, highId, foreign, newest, lowId).forEach { repository.addQueued(it, TestVideos.uploaded(it)) }

		val page = repository.findByOwner(owner, null, 0, 20)

		assertEquals(listOf(newest, lowId, highId, oldest).map { it.id }, page.items.map { it.id })
		assertEquals(4, page.total)
		assertTrue(page.items.none { it.userId == other })
	}

	@Test
	fun `filters by status and paginates with the total of the whole filter`() {
		val owner = UUID.randomUUID()
		val base = Instant.parse("2026-11-23T10:00:00Z")
		val videos = (0..4).map { TestVideos.video(owner, createdAt = base.plusSeconds(it.toLong())) }
		videos.forEach { repository.addQueued(it, TestVideos.uploaded(it)) }
		jdbc.sql("UPDATE videos SET status = 'COMPLETED' WHERE id IN (?, ?)").params(videos[0].id, videos[3].id).update()

		val completed = repository.findByOwner(owner, VideoStatus.COMPLETED, 0, 20)
		val queuedSecondPage = repository.findByOwner(owner, VideoStatus.QUEUED, 1, 2)

		assertEquals(listOf(videos[3].id, videos[0].id), completed.items.map { it.id })
		assertEquals(2, completed.total)
		assertEquals(3, queuedSecondPage.total)
		assertEquals(listOf(videos[1].id), queuedSecondPage.items.map { it.id })
		assertEquals(VideoStatus.COMPLETED, completed.items.first().status)
	}

	@Test
	fun `find by id and owner does not return the video of someone else`() {
		val video = TestVideos.video()
		repository.addQueued(video, TestVideos.uploaded(video))

		assertNull(repository.findByIdAndOwner(video.id, UUID.randomUUID()))
		assertNull(repository.findByIdAndOwner(UUID.randomUUID(), video.userId))
	}

	@Test
	fun `the database keeps the original filename as plain data`() {
		val video = TestVideos.video(filename = "açaí e café.mp4", email = TestData.uniqueEmail())
		repository.addQueued(video, TestVideos.uploaded(video))

		assertEquals("açaí e café.mp4", repository.findByIdAndOwner(video.id, video.userId)!!.originalFilename)
		assertTrue(jdbc.sql("SELECT count(*) FROM videos WHERE original_filename = ?").param(video.originalFilename).query(Int::class.java).single() >= 1)
	}
}
