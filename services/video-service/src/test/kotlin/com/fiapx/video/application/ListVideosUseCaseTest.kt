package com.fiapx.video.application

import com.fiapx.video.domain.InvalidListingException
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.InMemoryVideoRepository
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ListVideosUseCaseTest {

	private val repository = InMemoryVideoRepository()
	private val list = ListVideosUseCase(repository)
	private val get = GetVideoUseCase(repository)
	private val ana = UUID.randomUUID()
	private val bruno = UUID.randomUUID()

	private fun add(owner: UUID, createdAt: String, status: VideoStatus = VideoStatus.QUEUED) =
		TestVideos.video(ownerId = owner, createdAt = Instant.parse(createdAt), status = status).also {
			repository.addQueued(it, TestVideos.uploaded(it))
		}

	@Test
	fun `lists only the videos of the owner, from the newest to the oldest`() {
		val oldest = add(ana, "2026-11-23T10:00:00Z")
		val newest = add(ana, "2026-11-23T12:00:00Z")
		val middle = add(ana, "2026-11-23T11:00:00Z")
		add(bruno, "2026-11-23T13:00:00Z")

		val page = list.list(ana, null, 0, 20)

		assertEquals(listOf(newest, middle, oldest), page.items)
		assertEquals(3, page.total)
		assertEquals(0, page.page)
		assertEquals(20, page.size)
	}

	@Test
	fun `filters by status`() {
		add(ana, "2026-11-23T10:00:00Z")
		val done = add(ana, "2026-11-23T11:00:00Z", VideoStatus.COMPLETED)

		val page = list.list(ana, VideoStatus.COMPLETED, 0, 20)

		assertEquals(listOf(done), page.items)
		assertEquals(1, page.total)
	}

	@Test
	fun `a size above 100 is limited to 100`() {
		val page = list.list(ana, null, 0, 5000)

		assertEquals(100, page.size)
	}

	@Test
	fun `paginates and reports the total across pages`() {
		repeat(5) { add(ana, "2026-11-23T1$it:00:00Z") }

		val second = list.list(ana, null, 1, 2)

		assertEquals(2, second.items.size)
		assertEquals(5, second.total)
		assertTrue(list.list(ana, null, 3, 2).items.isEmpty())
	}

	@Test
	fun `a negative page or a size below 1 is invalid`() {
		assertThrows<InvalidListingException> { list.list(ana, null, -1, 20) }
		assertThrows<InvalidListingException> { list.list(ana, null, 0, 0) }
		assertThrows<InvalidListingException> { list.list(ana, null, 0, -3) }
	}

	@Test
	fun `a user without videos gets an empty page`() {
		add(bruno, "2026-11-23T10:00:00Z")

		val page = list.list(ana, null, 0, 20)

		assertTrue(page.items.isEmpty())
		assertEquals(0, page.total)
	}

	@Test
	fun `get returns the video of the owner`() {
		val video = add(ana, "2026-11-23T10:00:00Z")

		assertEquals(video, get.get(ana, video.id))
	}

	@Test
	fun `get of a video of another user and get of an unknown id fail the same way`() {
		val video = add(bruno, "2026-11-23T10:00:00Z")

		val other = assertThrows<VideoNotFoundException> { get.get(ana, video.id) }
		val unknown = assertThrows<VideoNotFoundException> { get.get(ana, UUID.randomUUID()) }

		assertEquals(other.message, unknown.message)
	}
}
