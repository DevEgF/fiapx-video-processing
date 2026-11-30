package com.fiapx.worker.infrastructure

import org.springframework.boot.context.properties.ConfigurationProperties
import java.nio.file.Path
import java.time.Duration

/**
 * Propriedades `app.worker.*`. A concorrência e o nome da fila são lidos pelo `@RabbitListener` por placeholder
 * (`app.worker.concurrency`, `app.worker.queue`); estão aqui para ficarem documentados num só lugar.
 */
@ConfigurationProperties("app.worker")
data class WorkerProperties(
	val queue: String = "video.process",
	val concurrency: Int = 2,
	/** Pasta onde cada processamento cria a sua; no cluster, um emptyDir. */
	val workDir: Path = Path.of(System.getProperty("java.io.tmpdir"), "worker"),
	/** Esperas entre as tentativas locais de download e de envio do zip (uma tentativa a mais que as esperas). */
	val storageRetryDelays: List<Duration> = listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)),
	val exchange: String = "fiapx.video",
	val confirmTimeout: Duration = Duration.ofSeconds(5),
	val ffmpeg: Ffmpeg = Ffmpeg(),
) {
	data class Ffmpeg(
		val binary: String = "ffmpeg",
		val timeout: Duration = Duration.ofMinutes(10),
	)
}
