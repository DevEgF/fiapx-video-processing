package com.fiapx.video.application

import com.fiapx.video.domain.AuthenticatedUser
import com.fiapx.video.domain.EmptyFileException
import com.fiapx.video.domain.FileTooLargeException
import com.fiapx.video.domain.UnsupportedFormatException
import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoStorage
import com.fiapx.video.domain.VideoUploaded
import org.slf4j.LoggerFactory
import java.io.InputStream
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * Recebe um vídeo. Ordem: (a) grava o objeto no armazenamento; (b) numa única transação, grava o vídeo
 * `QUEUED` e a linha de outbox `video.uploaded`. Se (a) falha, nada vai ao banco. Se (b) falha, o objeto é
 * apagado (melhor esforço), não resta linha de outbox e a falha segue para quem chamou (500). Um pedido
 * aceito, portanto, sempre tem o objeto e o evento.
 */
class UploadVideoUseCase(
	private val storage: VideoStorage,
	private val videos: VideoRepository,
	private val clock: Clock,
	private val maxSizeBytes: Long,
	private val idGenerator: () -> UUID = UUID::randomUUID,
	private val metrics: UploadMetrics = UploadMetrics.NONE,
) {

	fun upload(owner: AuthenticatedUser, filename: String, sizeBytes: Long, content: InputStream): Video {
		val originalFilename = UploadRules.displayName(filename)
		if (sizeBytes <= 0) throw EmptyFileException()
		val extension = UploadRules.extensionOf(originalFilename) ?: throw UnsupportedFormatException(UploadRules.ACCEPTED_EXTENSIONS)
		if (sizeBytes > maxSizeBytes) throw FileTooLargeException(maxSizeBytes)

		val videoId = idGenerator()
		val storageKey = "uploads/$videoId/source.$extension"
		storage.store(storageKey, content, sizeBytes)

		val now: Instant = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS)
		val video = Video(
			id = videoId,
			userId = owner.id,
			userEmail = owner.email,
			originalFilename = originalFilename,
			sizeBytes = sizeBytes,
			storageKey = storageKey,
			status = VideoStatus.QUEUED,
			createdAt = now,
			updatedAt = now,
		)
		val event = VideoUploaded(
			eventId = idGenerator(),
			occurredAt = now,
			videoId = videoId,
			userId = owner.id,
			userEmail = owner.email,
			originalFilename = originalFilename,
			storageKey = storageKey,
		)
		try {
			videos.addQueued(video, event)
		} catch (failure: Exception) {
			discard(storageKey)
			throw failure
		}
		metrics.uploadAccepted()
		return video
	}

	/** Melhor esforço: o objeto órfão não pode esconder a falha original. */
	private fun discard(storageKey: String) {
		try {
			storage.delete(storageKey)
		} catch (cleanupFailure: Exception) {
			log.warn("upload.cleanup_failed key={}", storageKey, cleanupFailure)
		}
	}

	private companion object {
		val log = LoggerFactory.getLogger(UploadVideoUseCase::class.java)
	}
}
