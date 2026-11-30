package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Evento de resultado do processamento, lido de `video.status` (contrato, seção 3.4). */
sealed interface StatusEvent {
	val eventId: UUID
	val occurredAt: Instant
	val videoId: UUID
}

/** `video.processing.started`: só o envelope. O worker o publica a cada entrega, então pode vir repetido. */
data class ProcessingStarted(
	override val eventId: UUID,
	override val occurredAt: Instant,
	override val videoId: UUID,
) : StatusEvent

/** `video.processing.completed`. O worker pode publicá-lo duas vezes para o mesmo vídeo. */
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
) : StatusEvent

/**
 * `video.processing.failed`. Vem do worker (vídeo inválido, tempo esgotado...) ou deste serviço, quando uma mensagem
 * morta esgota as tentativas; neste caso o serviço o publica pelo outbox e o recebe de volta em `video.status`.
 */
data class ProcessingFailed(
	override val eventId: UUID,
	override val occurredAt: Instant,
	override val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val reason: String,
) : StatusEvent {
	companion object {
		/** Chave de roteamento das filas `video.status` e `video.notification`. */
		const val ROUTING_KEY = "video.processing.failed"
	}
}
