package com.fiapx.video.domain

import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.Test
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** As regras da seção 3.3 do contrato aplicadas ao `Video`: só para a frente, estados finais, evento repetido ignorado. */
class VideoStatusTransitionTest {

	private val created = Instant.parse("2026-11-23T14:05:12Z")
	private val later = created.plusSeconds(30)
	private val latest = created.plusSeconds(60)

	private fun queued() = TestVideos.video(createdAt = created)

	@Test
	fun `QUEUED goes to PROCESSING and then to COMPLETED with the zip and the frame count`() {
		val video = queued()

		assertTrue(video.markProcessing(later))
		assertEquals(VideoStatus.PROCESSING, video.status)
		assertEquals(later, video.updatedAt)

		assertTrue(video.markCompleted("outputs/${video.id}/frames.zip", 128, latest))
		assertEquals(VideoStatus.COMPLETED, video.status)
		assertEquals("outputs/${video.id}/frames.zip", video.zipKey)
		assertEquals(128, video.frameCount)
		assertEquals(latest, video.updatedAt)
	}

	@Test
	fun `started after COMPLETED is ignored and does not touch the video or updated_at`() {
		val video = queued()
		video.markCompleted("outputs/x/frames.zip", 3, later)

		assertFalse(video.markProcessing(latest))

		assertEquals(VideoStatus.COMPLETED, video.status)
		assertEquals("outputs/x/frames.zip", video.zipKey)
		assertEquals(3, video.frameCount)
		assertEquals(later, video.updatedAt)
	}

	@Test
	fun `failed after COMPLETED is ignored and keeps the result`() {
		val video = queued()
		video.markCompleted("outputs/x/frames.zip", 3, later)

		assertFalse(video.markFailed("falhou", latest))

		assertEquals(VideoStatus.COMPLETED, video.status)
		assertNull(video.errorMessage)
		assertEquals(later, video.updatedAt)
	}

	@Test
	fun `completed straight from QUEUED is accepted because events can arrive out of order`() {
		val video = queued()

		assertTrue(video.markCompleted("outputs/x/frames.zip", 5, later))

		assertEquals(VideoStatus.COMPLETED, video.status)
		assertEquals(5, video.frameCount)
	}

	@Test
	fun `failed straight from QUEUED is accepted`() {
		val video = queued()

		assertTrue(video.markFailed("O arquivo enviado não é um vídeo válido.", later))

		assertEquals(VideoStatus.FAILED, video.status)
		assertEquals("O arquivo enviado não é um vídeo válido.", video.errorMessage)
	}

	@Test
	fun `a repeated event does not change updated_at`() {
		val video = queued()
		assertTrue(video.markProcessing(later))

		assertFalse(video.markProcessing(latest))

		assertEquals(later, video.updatedAt)
		assertEquals(VideoStatus.PROCESSING, video.status)
	}

	@Test
	fun `a repeated completed is ignored and keeps the first result`() {
		val video = queued()
		assertTrue(video.markCompleted("outputs/x/frames.zip", 3, later))

		assertFalse(video.markCompleted("outputs/outro/frames.zip", 99, latest))

		assertEquals("outputs/x/frames.zip", video.zipKey)
		assertEquals(3, video.frameCount)
		assertEquals(later, video.updatedAt)
	}

	@Test
	fun `completed after FAILED and started after FAILED are ignored, FAILED is final`() {
		val video = queued()
		assertTrue(video.markFailed("motivo", later))

		assertFalse(video.markCompleted("outputs/x/frames.zip", 3, latest))
		assertFalse(video.markProcessing(latest))

		assertEquals(VideoStatus.FAILED, video.status)
		assertNull(video.zipKey)
		assertEquals(later, video.updatedAt)
	}

	@Test
	fun `PROCESSING goes to FAILED with the reason`() {
		val video = queued()
		video.markProcessing(later)

		assertTrue(video.markFailed("tempo esgotado", latest))

		assertEquals(VideoStatus.FAILED, video.status)
		assertEquals("tempo esgotado", video.errorMessage)
	}

	@Test
	fun `the failure reason is cut at 500 characters without splitting a character`() {
		val video = queued()

		video.markFailed("a".repeat(499) + "😀" + "b".repeat(50), later)

		assertEquals(500, video.errorMessage!!.codePointCount(0, video.errorMessage!!.length))
		assertEquals("a".repeat(499) + "😀", video.errorMessage)
	}

	@Test
	fun `a NUL character, which PostgreSQL rejects in text, is dropped from the reason`() {
		val failed = StatusTransition.Failed("falha\u0000 no vídeo")

		assertEquals("falha no vídeo", failed.reason)
	}

	@Test
	fun `the source states of each transition are the single rule shared with the database`() {
		assertEquals(setOf(VideoStatus.QUEUED), StatusTransition.Started.allowedFrom)
		assertEquals(setOf(VideoStatus.QUEUED, VideoStatus.PROCESSING), StatusTransition.Completed("k", 1).allowedFrom)
		assertEquals(setOf(VideoStatus.QUEUED, VideoStatus.PROCESSING), StatusTransition.Failed("r").allowedFrom)
	}
}
