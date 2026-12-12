package com.fiapx.worker.application

import com.fiapx.worker.domain.EventPublisher
import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.InvalidVideoException
import com.fiapx.worker.domain.ObjectStorage
import com.fiapx.worker.domain.ProcessingCompleted
import com.fiapx.worker.domain.ProcessingEvent
import com.fiapx.worker.domain.ProcessingFailed
import com.fiapx.worker.domain.ProcessingStarted
import com.fiapx.worker.domain.ProcessingTimeoutException
import com.fiapx.worker.domain.PublishFailedException
import com.fiapx.worker.domain.RetryableProcessingException
import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.StoredObjectNotFoundException
import com.fiapx.worker.domain.VideoUploaded
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.util.UUID

/**
 * Processa um vídeo enviado: baixa, extrai um quadro por segundo, compacta, envia o zip e publica o resultado.
 *
 * Desfecho de cada falha (a mensagem original é a de `video.process`):
 * - não adianta repetir (vídeo inválido, tempo esgotado, objeto de origem inexistente): publica
 *   `video.processing.failed` e **retorna normalmente**, e a mensagem é confirmada;
 * - vale repetir (armazenamento que persiste depois das tentativas locais, falha ao publicar, exceção inesperada):
 *   lança [RetryableProcessingException], a mensagem volta à fila e **não** se publica `failed`; a falha final fica
 *   por conta da fila de mensagens mortas, depois do limite de entregas.
 *
 * A pasta de trabalho é própria de cada chamada e é apagada em todos os desfechos. A chave do zip é fixa
 * (`outputs/{videoId}/frames.zip`): reprocessar sobrescreve.
 *
 * @param retryDelays esperas entre as tentativas locais de download e de envio (uma tentativa a mais que as esperas).
 */
class ProcessVideoUseCase(
	private val storage: ObjectStorage,
	private val extractor: FrameExtractor,
	private val archiver: ZipArchiver,
	private val publisher: EventPublisher,
	private val clock: Clock,
	private val workRoot: Path,
	private val retryDelays: List<Duration>,
	private val sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
	private val metrics: ProcessingMetrics = ProcessingMetrics.NONE,
) {

	fun process(event: VideoUploaded) {
		val startedAt = clock.instant()
		var workDir: Path? = null
		// Só um desfecho concluído (zip enviado ou falha definitiva publicada) muda isto; qualquer exceção é "retry".
		var result = ProcessingResult.RETRY
		try {
			publish(ProcessingStarted(UUID.randomUUID(), startedAt, event.videoId))
			val outcome: ProcessingEvent = try {
				workDir = Files.createDirectories(workRoot).let { Files.createTempDirectory(it, "${event.videoId}-") }
				processIn(workDir, event, startedAt)
			} catch (invalid: InvalidVideoException) {
				failed(event, invalid.reason)
			} catch (timeout: ProcessingTimeoutException) {
				log.warn("processing.timeout videoId={} limit={}", event.videoId, timeout.limit)
				failed(event, "O processamento do vídeo passou do tempo máximo permitido.")
			} catch (missing: StoredObjectNotFoundException) {
				log.warn("processing.source-missing videoId={} storageKey={}", event.videoId, event.storageKey)
				failed(event, "O arquivo de vídeo enviado não foi encontrado.")
			} catch (retryable: RetryableProcessingException) {
				throw retryable
			} catch (unexpected: Exception) {
				log.error("processing.unexpected videoId={}", event.videoId, unexpected)
				throw RetryableProcessingException("falha inesperada ao processar ${event.videoId}", unexpected)
			}
			publish(outcome)
			result = if (outcome is ProcessingFailed) ProcessingResult.FAILED else ProcessingResult.COMPLETED
		} finally {
			workDir?.let(::deleteRecursively)
			metrics.processed(result, Duration.between(startedAt, clock.instant()))
		}
	}

	private fun processIn(workDir: Path, event: VideoUploaded, startedAt: java.time.Instant): ProcessingCompleted {
		val source = workDir.resolve("source")
		withLocalRetries("download") { storage.download(event.storageKey, source) }
		val frames = extractor.extract(source, workDir.resolve("frames"))
		val zip = workDir.resolve("frames.zip")
		val zipSize = archiver.zip(frames, zip)
		val zipKey = "outputs/${event.videoId}/frames.zip"
		withLocalRetries("upload") { storage.upload(zipKey, zip) }
		val finishedAt = clock.instant()
		return ProcessingCompleted(
			eventId = UUID.randomUUID(),
			occurredAt = finishedAt,
			videoId = event.videoId,
			userId = event.userId,
			userEmail = event.userEmail,
			originalFilename = event.originalFilename,
			zipKey = zipKey,
			frameCount = frames.size,
			zipSizeBytes = zipSize,
			durationMs = Duration.between(startedAt, finishedAt).toMillis(),
		)
	}

	private fun failed(event: VideoUploaded, reason: String) = ProcessingFailed(
		eventId = UUID.randomUUID(),
		occurredAt = clock.instant(),
		videoId = event.videoId,
		userId = event.userId,
		userEmail = event.userEmail,
		originalFilename = event.originalFilename,
		reason = reason.take(ProcessingFailed.MAX_REASON_LENGTH),
	)

	private fun publish(event: ProcessingEvent) {
		try {
			publisher.publish(event)
		} catch (failure: PublishFailedException) {
			throw RetryableProcessingException("falha ao publicar ${event.routingKey} de ${event.videoId}", failure)
		}
	}

	/** Falha de E/S do armazenamento que persiste depois das tentativas é repetível; "inexistente" nunca é repetido aqui. */
	private fun withLocalRetries(operation: String, action: () -> Unit) {
		var attempt = 0
		while (true) {
			try {
				action()
				return
			} catch (failure: StorageUnavailableException) {
				if (attempt >= retryDelays.size) {
					throw RetryableProcessingException("$operation falhou depois de ${attempt + 1} tentativas", failure)
				}
				log.warn("processing.storage-retry operation={} attempt={} cause={}", operation, attempt + 1, failure.message)
				try {
					sleeper(retryDelays[attempt])
				} catch (interrupted: InterruptedException) {
					Thread.currentThread().interrupt()
					throw RetryableProcessingException("interrompido durante a espera de $operation", interrupted)
				}
				attempt++
			}
		}
	}

	private fun deleteRecursively(dir: Path) {
		try {
			dir.toFile().deleteRecursively()
		} catch (failure: Exception) {
			log.warn("processing.cleanup-failed dir={}", dir, failure)
		}
		if (Files.exists(dir)) log.warn("processing.cleanup-incomplete dir={}", dir)
	}

	private companion object {
		val log = LoggerFactory.getLogger(ProcessVideoUseCase::class.java)
	}
}
