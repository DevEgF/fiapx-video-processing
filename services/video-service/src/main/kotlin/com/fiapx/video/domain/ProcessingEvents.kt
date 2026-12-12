package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/**
 * Evento de resultado do processamento lido de `video.status` (contrato, seção 3.4). Só carrega o que a transição de
 * estado usa: o leitor é tolerante com os demais campos, porque a fila não tem exchange de mensagens mortas e um evento
 * final descartado deixaria o vídeo preso em `PROCESSING`. [eventId] é só para diagnóstico.
 */
sealed interface StatusEvent {
	val videoId: UUID
	val eventId: UUID?
}

/** `video.processing.started`. O worker o publica a cada entrega, então pode vir repetido. */
data class ProcessingStarted(override val videoId: UUID, override val eventId: UUID? = null) : StatusEvent

/** `video.processing.completed`. O worker pode publicá-lo duas vezes para o mesmo vídeo. */
data class ProcessingCompleted(
	override val videoId: UUID,
	val zipKey: String,
	val frameCount: Int,
	override val eventId: UUID? = null,
) : StatusEvent

/** `video.processing.failed` vindo de `video.status`: do worker ou o eco do que este serviço publicou. */
data class ProcessingFailureReported(override val videoId: UUID, val reason: String, override val eventId: UUID? = null) : StatusEvent {
	companion object {
		/** Texto usado quando o evento chega sem motivo legível. */
		const val DEFAULT_REASON = "Falha no processamento do vídeo."
	}
}

/**
 * `video.processing.failed` completo (contrato 3.4), o que este serviço publica pelo outbox quando uma mensagem morta
 * esgota as tentativas. Ele o recebe de volta em `video.status` (como [ProcessingFailureReported]) e o ignora.
 */
data class ProcessingFailed(
	val eventId: UUID,
	val occurredAt: Instant,
	val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val reason: String,
) {
	companion object {
		/** Chave de roteamento das filas `video.status` e `video.notification`. */
		const val ROUTING_KEY = "video.processing.failed"
	}
}
