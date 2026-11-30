package com.fiapx.video.application

import com.fiapx.video.domain.AuthenticatedUser
import com.fiapx.video.domain.EmptyFileException
import com.fiapx.video.domain.FileTooLargeException
import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.UnsupportedFormatException
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.InMemoryVideoRepository
import com.fiapx.video.support.InMemoryVideoStorage
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.TestData
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayInputStream
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class UploadVideoUseCaseTest {

	private val storage = InMemoryVideoStorage()
	private val videos = InMemoryVideoRepository()
	private val clock = Clock.fixed(Instant.parse("2026-11-23T14:05:12.481Z"), ZoneOffset.UTC)
	private val videoId = UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60")
	private val eventId = UUID.fromString("6f1c2a8e-3b4d-4e5f-9a1b-2c3d4e5f6a7b")
	private val ids = ArrayDeque(listOf(videoId, eventId))
	private val owner = AuthenticatedUser(UUID.randomUUID(), TestData.uniqueEmail("ana"))
	private val useCase = UploadVideoUseCase(storage, videos, clock, MAX_SIZE, ids::removeFirst)

	@Test
	fun `a valid mp4 is stored under uploads id source mp4 and registered as QUEUED with its outbox event`() {
		val content = TestData.randomBytes(2048)

		val video = useCase.upload(owner, "aula-01.mp4", content.size.toLong(), ByteArrayInputStream(content))

		val key = "uploads/$videoId/source.mp4"
		assertContentEquals(content, storage.objects[key])
		assertEquals(videoId, video.id)
		assertEquals(VideoStatus.QUEUED, video.status)
		assertEquals(key, video.storageKey)
		assertEquals(owner.id, video.userId)
		assertEquals(owner.email, video.userEmail)
		assertEquals("aula-01.mp4", video.originalFilename)
		assertEquals(content.size.toLong(), video.sizeBytes)
		assertEquals(Instant.parse("2026-11-23T14:05:12.481Z"), video.createdAt)
		assertEquals(video.createdAt, video.updatedAt)
		assertEquals(listOf(video), videos.videos)
		val event = videos.events.single()
		assertEquals(eventId, event.eventId)
		assertEquals(video.createdAt, event.occurredAt)
		assertEquals(videoId, event.videoId)
		assertEquals(owner.id, event.userId)
		assertEquals(owner.email, event.userEmail)
		assertEquals("aula-01.mp4", event.originalFilename)
		assertEquals(key, event.storageKey)
	}

	@ParameterizedTest
	@ValueSource(strings = ["a.mp4", "a.avi", "a.mov", "a.mkv", "a.wmv", "a.flv", "a.webm", "A.MP4", "a.MkV"])
	fun `every accepted extension is accepted regardless of case and the key carries it in lowercase`(filename: String) {
		useCase.upload(owner, filename, 3, ByteArrayInputStream(byteArrayOf(1, 2, 3)))

		assertEquals(listOf("uploads/$videoId/source.${filename.substringAfterLast('.').lowercase()}"), storage.objects.keys.toList())
	}

	@Test
	fun `a path traversal filename never reaches the key and is stored as data without path components`() {
		val video = useCase.upload(owner, "../../etc/passwd.mp4", 3, ByteArrayInputStream(byteArrayOf(1, 2, 3)))

		assertEquals("uploads/$videoId/source.mp4", video.storageKey)
		assertEquals(listOf("uploads/$videoId/source.mp4"), storage.objects.keys.toList())
		assertEquals("passwd.mp4", video.originalFilename)
		assertEquals("passwd.mp4", videos.events.single().originalFilename)
	}

	@Test
	fun `windows separators and control characters are removed from the stored name and it is cut at 255 characters`() {
		val long = "x".repeat(300) + ".mp4"

		val windows = useCase.upload(owner, "C:\\Users\\ana\\vi\u0000de\u0007o.mp4", 1, ByteArrayInputStream(byteArrayOf(1)))
		ids.addAll(listOf(UUID.randomUUID(), UUID.randomUUID()))
		val cut = useCase.upload(owner, long, 1, ByteArrayInputStream(byteArrayOf(1)))

		assertEquals("video.mp4", windows.originalFilename)
		assertEquals(255, cut.originalFilename.codePointCount(0, cut.originalFilename.length))
		assertTrue(cut.storageKey.endsWith("/source.mp4"))
	}

	@Test
	fun `unicode format characters such as the right to left override are removed from the stored name`() {
		val video = useCase.upload(owner, "aula\u202Egpj.mp4\u200B", 1, ByteArrayInputStream(byteArrayOf(1)))

		assertEquals("aulagpj.mp4", video.originalFilename)
		assertEquals("uploads/$videoId/source.mp4", video.storageKey)
	}

	@Test
	fun `a name with emoji is cut by code points and never in the middle of a character`() {
		val name = "\uD83D\uDE00".repeat(300) + ".mp4"

		val video = useCase.upload(owner, name, 1, ByteArrayInputStream(byteArrayOf(1)))

		assertEquals(255, video.originalFilename.codePointCount(0, video.originalFilename.length))
		// Nenhuma metade solta de par substituto: o texto sobrevive a uma ida e volta em UTF-8.
		assertEquals(video.originalFilename, String(video.originalFilename.toByteArray(Charsets.UTF_8), Charsets.UTF_8))
		assertTrue(video.originalFilename.codePoints().noneMatch { it in 0xD800..0xDFFF })
	}

	@ParameterizedTest
	@ValueSource(strings = ["notas.txt", "video", "video.mp4.exe", ".mp4x", "mp4", "..", "arquivo.", ""])
	fun `a name without an accepted extension is refused and nothing is stored`(filename: String) {
		assertThrows<UnsupportedFormatException> { useCase.upload(owner, filename, 3, ByteArrayInputStream(byteArrayOf(1, 2, 3))) }

		assertTrue(storage.objects.isEmpty())
		assertTrue(videos.videos.isEmpty())
		assertTrue(videos.events.isEmpty())
	}

	@Test
	fun `an empty file is refused and nothing is stored`() {
		assertThrows<EmptyFileException> { useCase.upload(owner, "vazio.mp4", 0, ByteArrayInputStream(ByteArray(0))) }

		assertTrue(storage.objects.isEmpty())
		assertTrue(videos.videos.isEmpty())
	}

	@Test
	fun `a file above the limit is refused, and exactly the limit is accepted`() {
		assertThrows<FileTooLargeException> { useCase.upload(owner, "grande.mp4", MAX_SIZE + 1, ByteArrayInputStream(ByteArray(1))) }
		assertTrue(storage.objects.isEmpty())

		useCase.upload(owner, "limite.mp4", MAX_SIZE, ByteArrayInputStream(ByteArray(MAX_SIZE.toInt())))

		assertEquals(1, storage.objects.size)
	}

	@Test
	fun `when the database write fails the object is deleted, no outbox event exists and the failure propagates`() {
		val failure = IllegalStateException("banco fora do ar")
		videos.failure = failure

		val thrown = assertThrows<IllegalStateException> { useCase.upload(owner, "aula.mp4", 3, ByteArrayInputStream(byteArrayOf(1, 2, 3))) }

		assertEquals(failure, thrown)
		assertTrue(videos.videos.isEmpty())
		assertTrue(videos.events.isEmpty())
		assertEquals(listOf("uploads/$videoId/source.mp4"), storage.deleted)
		assertTrue(storage.objects.isEmpty())
	}

	@Test
	fun `when the database write and the cleanup both fail the original failure still propagates and the cleanup failure is logged`() {
		val failure = IllegalStateException("banco fora do ar")
		videos.failure = failure
		storage.failOnDelete = IllegalStateException("armazenamento fora do ar")

		val thrown = LogCapture.capturing(UploadVideoUseCase::class.java.name) { logs ->
			val thrown = assertThrows<IllegalStateException> { useCase.upload(owner, "aula.mp4", 3, ByteArrayInputStream(byteArrayOf(1, 2, 3))) }
			val warning = logs.events.single()
			assertEquals("WARN", warning.level.toString())
			assertTrue(warning.formattedMessage.contains("uploads/$videoId/source.mp4"))
			thrown
		}

		assertEquals(failure, thrown)
		assertTrue(videos.events.isEmpty())
	}

	@Test
	fun `when the storage fails nothing is written to the database`() {
		storage.failOnStore = StorageUnavailableException(IllegalStateException("sem rede"))

		assertThrows<StorageUnavailableException> { useCase.upload(owner, "aula.mp4", 3, ByteArrayInputStream(byteArrayOf(1, 2, 3))) }

		assertTrue(videos.videos.isEmpty())
		assertTrue(videos.events.isEmpty())
		assertTrue(storage.deleted.isEmpty())
	}

	private companion object {
		const val MAX_SIZE = 4096L
	}
}
