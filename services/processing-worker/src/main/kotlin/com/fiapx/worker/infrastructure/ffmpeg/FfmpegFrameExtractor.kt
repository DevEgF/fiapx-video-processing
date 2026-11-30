package com.fiapx.worker.infrastructure.ffmpeg

import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.InvalidVideoException
import com.fiapx.worker.domain.ProcessingTimeoutException
import com.fiapx.worker.domain.RetryableProcessingException
import org.slf4j.LoggerFactory
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Extrai um quadro por segundo com o ffmpeg:
 * `ffmpeg -nostdin -hide_banner -loglevel error -i <entrada> -vf fps=1 -y <dir>/frame_%04d.png`.
 *
 * - A saída do processo é lida enquanto ele roda (senão o buffer do pipe enche e o ffmpeg trava); só o final dela é
 *   guardado, para o log. O motivo devolvido ao usuário nunca leva essa saída.
 * - Passando de [timeout], o processo e todos os descendentes dele são encerrados à força.
 * - Saída com erro, ou sem nenhum quadro, é [InvalidVideoException]: repetir não adianta.
 */
class FfmpegFrameExtractor(
	private val binary: String = "ffmpeg",
	private val timeout: Duration = Duration.ofMinutes(10),
) : FrameExtractor {

	override fun extract(video: Path, outputDir: Path): List<Path> {
		Files.createDirectories(outputDir)
		val command = listOf(
			binary, "-nostdin", "-hide_banner", "-loglevel", "error",
			"-i", video.toString(), "-vf", "fps=1", "-y", outputDir.resolve("frame_%04d.png").toString(),
		)
		val process = ProcessBuilder(command).redirectErrorStream(true).start()
		val tail = TailReader(process.inputStream).also { it.start() }
		try {
			if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				kill(process)
				log.warn("ffmpeg.timeout video={} limit={}", video.fileName, timeout)
				throw ProcessingTimeoutException(timeout)
			}
		} catch (interrupted: InterruptedException) {
			kill(process)
			Thread.currentThread().interrupt()
			throw RetryableProcessingException("interrompido enquanto o ffmpeg rodava", interrupted)
		} finally {
			tail.join(JOIN_MILLIS)
		}
		val frames = Files.list(outputDir).use { stream ->
			stream.filter { it.fileName.toString().matches(FRAME) }.sorted().toList()
		}
		if (process.exitValue() != 0 || frames.isEmpty()) {
			log.warn("ffmpeg.failed video={} exitCode={} frames={} output={}", video.fileName, process.exitValue(), frames.size, tail.text())
			throw InvalidVideoException("O arquivo enviado não é um vídeo válido ou está corrompido.")
		}
		return frames
	}

	private fun kill(process: Process) {
		process.descendants().forEach { it.destroyForcibly() }
		process.destroyForcibly()
		process.waitFor(JOIN_MILLIS, TimeUnit.MILLISECONDS)
	}

	/** Lê o fluxo até o fim, guardando só os últimos [LIMIT] caracteres. */
	private class TailReader(private val stream: InputStream) : Thread("ffmpeg-output") {
		private val buffer = StringBuilder()

		init {
			isDaemon = true
		}

		override fun run() {
			try {
				stream.bufferedReader(Charsets.UTF_8).use { reader ->
					val chunk = CharArray(4096)
					while (true) {
						val read = reader.read(chunk)
						if (read < 0) break
						synchronized(buffer) {
							buffer.append(chunk, 0, read)
							if (buffer.length > LIMIT) buffer.delete(0, buffer.length - LIMIT)
						}
					}
				}
			} catch (_: java.io.IOException) {
				// O processo foi encerrado: o fluxo fecha.
			}
		}

		fun text(): String = synchronized(buffer) { buffer.toString().trim() }
	}

	private companion object {
		val log = LoggerFactory.getLogger(FfmpegFrameExtractor::class.java)
		val FRAME = Regex("frame_\\d{4,}\\.png")
		const val LIMIT = 2000
		const val JOIN_MILLIS = 2000L
	}
}
