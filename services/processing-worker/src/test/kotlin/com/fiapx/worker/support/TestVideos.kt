package com.fiapx.worker.support

import com.fiapx.worker.domain.VideoUploaded
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Fábricas de dados para os testes, incluindo uma amostra de vídeo gerada pelo ffmpeg de verdade. */
object TestVideos {

	/** Gera um vídeo de [seconds] segundos (padrão de teste do ffmpeg, 320x240, 10 quadros por segundo). */
	fun sample(target: Path, seconds: Int = 3): Path {
		val process = ProcessBuilder(
			"ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error",
			"-f", "lavfi", "-i", "testsrc=duration=$seconds:size=320x240:rate=10",
			"-pix_fmt", "yuv420p", "-y", target.toString(),
		).redirectErrorStream(true).start()
		val output = process.inputStream.readAllBytes().toString(Charsets.UTF_8)
		check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "ffmpeg não gerou a amostra: $output" }
		return target
	}

	fun sampleBytes(seconds: Int = 3): ByteArray {
		val dir = Files.createTempDirectory("amostra")
		try {
			return Files.readAllBytes(sample(dir.resolve("amostra.mp4"), seconds))
		} finally {
			dir.toFile().deleteRecursively()
		}
	}

	fun uploaded(
		videoId: UUID = UUID.randomUUID(),
		storageKey: String = "uploads/$videoId/source.mp4",
		filename: String = "aula.mp4",
	) = VideoUploaded(
		eventId = UUID.randomUUID(),
		occurredAt = Instant.parse("2026-11-23T14:05:12.481Z"),
		videoId = videoId,
		userId = UUID.randomUUID(),
		userEmail = TestData.uniqueEmail(),
		originalFilename = filename,
		storageKey = storageKey,
	)

	/** O evento como o video-service o publica. */
	fun uploadedJson(event: VideoUploaded): String =
		"""{"eventId":"${event.eventId}","occurredAt":"${event.occurredAt}","videoId":"${event.videoId}",""" +
			""""userId":"${event.userId}","userEmail":"${event.userEmail}","originalFilename":"${event.originalFilename}",""" +
			""""storageKey":"${event.storageKey}"}"""
}
