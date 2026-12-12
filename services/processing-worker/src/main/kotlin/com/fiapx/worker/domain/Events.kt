package com.fiapx.worker.domain

import java.time.Instant
import java.util.UUID

/** Evento consumido de `video.process`: o vídeo enviado, pronto para ser processado (contrato 3.4). */
data class VideoUploaded(
	val eventId: UUID,
	val occurredAt: Instant,
	val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val storageKey: String,
) {
	companion object {
		const val ROUTING_KEY = "video.uploaded"
	}
}

/** Eventos publicados pelo worker em `fiapx.video`. */
sealed interface ProcessingEvent {
	val eventId: UUID
	val occurredAt: Instant
	val videoId: UUID
	val routingKey: String
}

data class ProcessingStarted(
	override val eventId: UUID,
	override val occurredAt: Instant,
	override val videoId: UUID,
) : ProcessingEvent {
	override val routingKey: String get() = ROUTING_KEY

	companion object {
		const val ROUTING_KEY = "video.processing.started"
	}
}

data class ProcessingCompleted(
	override val eventId: UUID,
	override val occurredAt: Instant,
	override val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val zipKey: String,
	val frameCount: Int,
	val zipSizeBytes: Long,
	val durationMs: Long,
) : ProcessingEvent {
	override val routingKey: String get() = ROUTING_KEY

	companion object {
		const val ROUTING_KEY = "video.processing.completed"
	}
}

data class ProcessingFailed(
	override val eventId: UUID,
	override val occurredAt: Instant,
	override val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	/** Frase curta em português, própria para o usuário: sem caminho, pilha nem saída crua do ffmpeg. */
	val reason: String,
) : ProcessingEvent {
	override val routingKey: String get() = ROUTING_KEY

	companion object {
		const val ROUTING_KEY = "video.processing.failed"
		const val MAX_REASON_LENGTH = 500
	}
}
