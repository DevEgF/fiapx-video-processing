package com.fiapx.worker.infrastructure.ffmpeg

import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.InvalidVideoException
import com.fiapx.worker.domain.ProcessingTimeoutException
import com.fiapx.worker.domain.RetryableProcessingException
import org.slf4j.LoggerFactory
import java.io.InputStream
import java.nio.file.Files
import java.math.BigInteger
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Extrai um quadro por segundo com o ffmpeg:
 * `ffmpeg -nostdin -hide_banner -loglevel error -threads <n> -i <entrada> -vf fps=1 -y <dir>/frame_%04d.png`.
 * O `-threads` limita as threads de decodificação: o ffmpeg enxerga os núcleos do nó, não o limite de CPU do pod, e
 * sem o teto dois ffmpeg somados à JVM chegam ao limite de memória. Não muda a saída.
 *
 * - A saída do processo é lida enquanto ele roda (senão o buffer do pipe enche e o ffmpeg trava); só o final dela é
 *   guardado, para o log. O motivo devolvido ao usuário nunca leva essa saída.
 * - Passando de [timeout], o processo e todos os descendentes dele são encerrados à força.
 * - Saída com erro, ou sem nenhum quadro, é [InvalidVideoException]: repetir não adianta.
 * - Código de 129 a 159 é morte por sinal (128 + o número do sinal; por exemplo 137, o kernel matando por falta de
 *   memória): não diz nada sobre o vídeo, então é [RetryableProcessingException] e a mensagem volta à fila. O limite de
 *   cima é 159 e não "128 ou mais" porque os próprios códigos de erro do ffmpeg passam de 128: um arquivo inválido sai
 *   com 183 (AVERROR_INVALIDDATA), e esse caso é [InvalidVideoException].
 */
class FfmpegFrameExtractor(
	private val binary: String = "ffmpeg",
	private val timeout: Duration = Duration.ofMinutes(10),
	private val threads: Int = 2,
) : FrameExtractor {

	init {
		require(threads >= 1) { "threads deve ser pelo menos 1" }
	}

	override fun extract(video: Path, outputDir: Path): List<Path> {
		Files.createDirectories(outputDir)
		val command = listOf(
			binary, "-nostdin", "-hide_banner", "-loglevel", "error",
			"-threads", threads.toString(), "-i", video.toString(), "-vf", "fps=1", "-y", outputDir.resolve("frame_%04d.png").toString(),
		)
		val process = ProcessBuilder(command).redirectErrorStream(true).start()
		val tail = TailReader(process.inputStream).also { it.start() }
		try {
			if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				kill(process)
				throw ProcessingTimeoutException(timeout)
			}
		} catch (interrupted: InterruptedException) {
			kill(process)
			Thread.currentThread().interrupt()
			throw RetryableProcessingException("interrompido enquanto o ffmpeg rodava", interrupted)
		} finally {
			tail.join(JOIN_MILLIS)
		}
		// Ordem pelo número do quadro: por nome, frame_10000 viria antes de frame_1001 (o %04d só garante 4 dígitos).
		val frames = Files.list(outputDir).use { stream ->
			stream.filter { FRAME.matches(it.fileName.toString()) }.sorted(compareBy { frameNumber(it) }).toList()
		}
		val exitCode = process.exitValue()
		if (exitCode in SIGNAL_EXITS) {
			log.warn("ffmpeg.killed video={} exitCode={} output={}", video.fileName, exitCode, tail.text())
			throw RetryableProcessingException("o ffmpeg foi encerrado por sinal (código $exitCode)")
		}
		if (exitCode != 0 || frames.isEmpty()) {
			log.warn("ffmpeg.failed video={} exitCode={} frames={} output={}", video.fileName, exitCode, frames.size, tail.text())
			throw InvalidVideoException("O arquivo enviado não é um vídeo válido ou está corrompido.")
		}
		return frames
	}

	// BigInteger: o índice tem 4 dígitos ou mais e um nome com 19+ dígitos estouraria o Long.
	private fun frameNumber(frame: Path): BigInteger = BigInteger(FRAME.matchEntire(frame.fileName.toString())!!.groupValues[1])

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
		val FRAME = Regex("frame_(\\d{4,})\\.png")
		val SIGNAL_EXITS = 129..159
		const val LIMIT = 2000
		const val JOIN_MILLIS = 2000L
	}
}
