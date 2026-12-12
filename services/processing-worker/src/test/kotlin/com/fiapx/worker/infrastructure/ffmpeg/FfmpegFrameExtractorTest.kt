package com.fiapx.worker.infrastructure.ffmpeg

import com.fiapx.worker.domain.InvalidVideoException
import com.fiapx.worker.domain.ProcessingTimeoutException
import com.fiapx.worker.domain.RetryableProcessingException
import com.fiapx.worker.support.LogCapture
import com.fiapx.worker.support.TestVideos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** O extrator com o ffmpeg de verdade; os casos de binário falso usam um script criado na hora. */
class FfmpegFrameExtractorTest {

	@TempDir
	lateinit var dir: Path

	private lateinit var logs: LogCapture

	@BeforeEach
	fun captureLogs() {
		// O aviso com a saída do ffmpeg é esperado nestes casos e não vai para a saída dos testes.
		logs = LogCapture.open(FfmpegFrameExtractor::class.java.name)
	}

	@AfterEach
	fun releaseLogs() = logs.close()

	private val outputDir get() = dir.resolve("frames")

	private fun script(name: String, body: String): String {
		val file = dir.resolve(name)
		Files.writeString(file, "#!/bin/sh\n$body\n")
		Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"))
		return file.toString()
	}

	@Test
	fun `a 3 second video gives exactly 3 frames, frame_0001 to frame_0003, in order`() {
		val video = TestVideos.sample(dir.resolve("amostra.mp4"), seconds = 3)

		val frames = FfmpegFrameExtractor().extract(video, outputDir)

		assertEquals(listOf("frame_0001.png", "frame_0002.png", "frame_0003.png"), frames.map { it.fileName.toString() })
		assertTrue(frames.all { Files.size(it) > 0 && it.parent == outputDir })
	}

	@Test
	fun `a text file named like a video is an invalid video with a short reason`() {
		val fake = Files.writeString(dir.resolve("falso.mp4"), "isto não é um vídeo\n".repeat(50))

		val failure = assertThrows<InvalidVideoException> { FfmpegFrameExtractor().extract(fake, outputDir) }

		// A saída crua do ffmpeg vai para o log, não para o motivo.
		assertTrue(logs.events.any { it.level.toString() == "WARN" && it.formattedMessage.contains("output=") })

		assertTrue(failure.reason.isNotBlank() && failure.reason.length <= 200)
		assertFalse(failure.reason.contains(dir.toString()))
		assertFalse(failure.reason.contains("falso.mp4"))
	}

	@Test
	fun `a timeout kills the process and its children and raises ProcessingTimeoutException`() {
		val binary = script(
			"dorme.sh",
			"""echo ${'$'}${'$'} > "${dir}/pai.pid"; sleep 30 & echo ${'$'}! > "${dir}/filho.pid"; wait""",
		)
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")
		val started = System.nanoTime()

		assertThrows<ProcessingTimeoutException> {
			FfmpegFrameExtractor(binary, Duration.ofSeconds(1)).extract(video, outputDir)
		}

		val elapsedSeconds = (System.nanoTime() - started) / 1_000_000_000.0
		assertTrue(elapsedSeconds < 10, "levou $elapsedSeconds s")
		for (pidFile in listOf("pai.pid", "filho.pid")) {
			val pid = Files.readString(dir.resolve(pidFile)).trim().toLong()
			assertTrue(waitUntilDead(pid), "o processo $pidFile ($pid) continua vivo")
		}
	}

	@Test
	fun `a flood of output does not block the process`() {
		val binary = script("barulho.sh", "yes erro | head -c 2000000 >&2; exit 1")
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

		assertThrows<InvalidVideoException> { FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir) }
	}

	@Test
	fun `exit 0 without any frame is an invalid video`() {
		val binary = script("vazio.sh", "exit 0")
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

		assertThrows<InvalidVideoException> { FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir) }
	}

	@Test
	fun `the command line is the required one`() {
		val binary = script("args.sh", """printf '%s\n' "${'$'}@" > "${dir}/args.txt"; exit 0""")
		val video = Files.writeString(dir.resolve("entrada.mp4"), "x")

		// O script não gera frames: só interessa a linha de comando que ele recebeu.
		assertThrows<InvalidVideoException> { FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir) }

		assertEquals(
			listOf(
				"-nostdin", "-hide_banner", "-loglevel", "error", "-threads", "2",
				"-i", video.toString(), "-vf", "fps=1", "-y", "$outputDir/frame_%04d.png",
			),
			Files.readAllLines(dir.resolve("args.txt")),
		)
	}

	@Test
	fun `the thread count is configurable and goes right before the input`() {
		val binary = script("args.sh", """printf '%s\n' "${'$'}@" > "${dir}/args.txt"; exit 0""")
		val video = Files.writeString(dir.resolve("entrada.mp4"), "x")

		assertThrows<InvalidVideoException> { FfmpegFrameExtractor(binary, Duration.ofSeconds(30), threads = 4).extract(video, outputDir) }

		val args = Files.readAllLines(dir.resolve("args.txt"))
		assertEquals(listOf("-threads", "4", "-i"), args.subList(4, 7))
	}

	@Test
	fun `fewer than one thread is refused`() {
		assertThrows<IllegalArgumentException> { FfmpegFrameExtractor(threads = 0) }
	}

	@Test
	fun `a process killed by a signal is retryable, not an invalid video`() {
		for (code in listOf(137, 143, 139, 134, 129, 159)) {
			val binary = script("morto$code.sh", "exit $code")
			val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

			assertThrows<RetryableProcessingException>("código $code") {
				FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir)
			}
		}
	}

	@Test
	fun `ordinary error exits, also above 128 like the 183 ffmpeg gives for invalid data, are invalid videos`() {
		for (code in listOf(1, 127, 128, 160, 183, 255)) {
			val binary = script("erro$code.sh", "exit $code")
			val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

			assertThrows<InvalidVideoException>("código $code") { FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir) }
		}
	}

	@Test
	fun `frames are ordered by number, also past 9999 frames`() {
		val binary = script(
			"muitos.sh",
			"""for a; do last=${'$'}a; done; d=${'$'}(dirname "${'$'}last"); for n in 10000 1001 9999 10001 1002; do echo x > "${'$'}d/frame_${'$'}n.png"; done""",
		)
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

		val frames = FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir)

		assertEquals(
			listOf("frame_1001.png", "frame_1002.png", "frame_9999.png", "frame_10000.png", "frame_10001.png"),
			frames.map { it.fileName.toString() },
		)
	}

	@Test
	fun `an absurdly long frame index sorts last and does not throw`() {
		val huge = "1".repeat(25)
		val binary = script(
			"enorme.sh",
			"""for a; do last=${'$'}a; done; d=${'$'}(dirname "${'$'}last"); for n in 0002 $huge 0001 10001; do echo x > "${'$'}d/frame_${'$'}n.png"; done""",
		)
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

		val frames = FfmpegFrameExtractor(binary, Duration.ofSeconds(30)).extract(video, outputDir)

		assertEquals(
			listOf("frame_0001.png", "frame_0002.png", "frame_10001.png", "frame_$huge.png"),
			frames.map { it.fileName.toString() },
		)
	}

	@Test
	fun `a binary that cannot be started is an error that is not an invalid video`() {
		val video = Files.writeString(dir.resolve("qualquer.mp4"), "x")

		assertThrows<java.io.IOException> { FfmpegFrameExtractor(dir.resolve("nao-existe").toString()).extract(video, outputDir) }
	}

	private fun waitUntilDead(pid: Long): Boolean {
		val deadline = System.nanoTime() + 5_000_000_000L
		while (System.nanoTime() < deadline) {
			val handle = java.util.Optional.ofNullable(ProcessHandle.of(pid).orElse(null))
			if (handle.isEmpty || !handle.get().isAlive) return true
			Thread.sleep(50)
		}
		return false
	}
}
