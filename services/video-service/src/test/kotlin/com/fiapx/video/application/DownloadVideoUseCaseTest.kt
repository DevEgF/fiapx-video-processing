package com.fiapx.video.application

import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoNotReadyException
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.InMemoryVideoRepository
import com.fiapx.video.support.InMemoryVideoStorage
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DownloadVideoUseCaseTest {

	private val videos = InMemoryVideoRepository()
	private val storage = InMemoryVideoStorage()
	private val useCase = DownloadVideoUseCase(videos, storage)
	private val owner = UUID.randomUUID()

	private fun completed(filename: String = "aula-01.mp4", ownerId: UUID = owner, bytes: ByteArray = TestData.randomBytes(300)) =
		TestVideos.video(ownerId = ownerId, filename = filename).also {
			videos.videos += it
			it.markCompleted("outputs/${it.id}/frames.zip", 3, Instant.parse("2026-11-23T14:06:00Z"))
			storage.objects["outputs/${it.id}/frames.zip"] = bytes
		}

	private fun nameFor(filename: String) = useCase.open(owner, completed(filename).id).also { it.close() }.filename

	@Test
	fun `the owner of a COMPLETED video gets the zip stream, its size and the file name without the extension`() {
		val bytes = TestData.randomBytes(500)
		val video = completed(bytes = bytes)

		useCase.open(owner, video.id).use { download ->
			assertEquals("aula-01_frames.zip", download.filename)
			assertEquals(500, download.content.sizeBytes)
			assertContentEquals(bytes, download.content.stream.readAllBytes())
		}
	}

	@Test
	fun `quotes, slashes, backslashes and line breaks are removed from the name`() {
		assertEquals("abX-Evil: 1_frames.zip", nameFor("a\"b\r\nX-Evil: 1.mp4"))
		assertEquals("abcd_frames.zip", nameFor("a/b\\c\"d.mp4"))
	}

	@Test
	fun `control and format characters are removed from the name, and non ASCII letters stay`() {
		assertEquals("aula_frames.zip", nameFor("au\u0000la\u202E\u200B\u0085.mp4"))
		assertEquals("Programação_frames.zip", nameFor("Programação.mov"))
	}

	@Test
	fun `only the last extension is dropped and a name without one is kept whole`() {
		assertEquals("a.b_frames.zip", nameFor("a.b.mp4"))
		assertEquals("aula_frames.zip", nameFor("aula"))
	}

	@Test
	fun `when nothing is left of the name the file is video_frames_zip`() {
		assertEquals("video_frames.zip", nameFor(".mp4"))
		assertEquals("video_frames.zip", nameFor("\"\"\\//.mp4"))
		assertEquals("video_frames.zip", nameFor("\r\n.mp4"))
		assertEquals("video_frames.zip", nameFor("   .mp4"))
	}

	@Test
	fun `a video of someone else and a video that does not exist are the same error, with the same message`() {
		val foreign = completed(ownerId = UUID.randomUUID())

		val other = assertThrows<VideoNotFoundException> { useCase.open(owner, foreign.id) }
		val missing = assertThrows<VideoNotFoundException> { useCase.open(owner, UUID.randomUUID()) }

		assertEquals(missing.message, other.message)
	}

	@Test
	fun `a video that is not COMPLETED is not ready and says which state it is in, without touching the storage`() {
		for (status in listOf(VideoStatus.QUEUED, VideoStatus.PROCESSING, VideoStatus.FAILED)) {
			val video = TestVideos.video(ownerId = owner, status = status).also { videos.videos += it }

			val failure = assertThrows<VideoNotReadyException>(status.name) { useCase.open(owner, video.id) }

			assertContains(failure.message!!, status.name)
		}
		assertTrue(storage.opened.isEmpty())
	}

	@Test
	fun `a COMPLETED video whose zip is missing from the storage is an internal inconsistency that names the video`() {
		val video = completed()
		storage.objects.clear()

		val failure = assertThrows<IllegalStateException> { useCase.open(owner, video.id) }

		assertContains(failure.message!!, video.id.toString())
	}

	@Test
	fun `a COMPLETED video without a zip key is an internal inconsistency`() {
		val video = TestVideos.video(ownerId = owner, status = VideoStatus.COMPLETED).also { videos.videos += it }

		assertThrows<IllegalStateException> { useCase.open(owner, video.id) }
	}

	@Test
	fun `a storage that is down is reported as unavailable`() {
		val video = completed()
		storage.failOnOpen = StorageUnavailableException(IllegalStateException("fora"))

		assertThrows<StorageUnavailableException> { useCase.open(owner, video.id) }
	}
}
