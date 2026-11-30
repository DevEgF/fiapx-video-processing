package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Estados do vídeo (contrato, seção 3.3). Aqui só nasce `QUEUED`; as transições são da tarefa de processamento. */
enum class VideoStatus { QUEUED, PROCESSING, COMPLETED, FAILED }

/** Usuário que fez a requisição, extraído do JWT (`sub` e `email`). */
data class AuthenticatedUser(val id: UUID, val email: String)

/**
 * Vídeo enviado. [originalFilename] é só dado de exibição (já sem componentes de caminho); a chave
 * do objeto, [storageKey], nunca contém o nome original.
 */
data class Video(
	val id: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val sizeBytes: Long,
	val storageKey: String,
	val status: VideoStatus,
	val createdAt: Instant,
	val updatedAt: Instant,
	val zipKey: String? = null,
	val frameCount: Int? = null,
	val errorMessage: String? = null,
)

/** Uma página da listagem; [total] conta todos os vídeos que casam com o filtro, não só os da página. */
data class VideoPage(val items: List<Video>, val page: Int, val size: Int, val total: Long)

/**
 * Evento `video.uploaded` (contrato, seção 3.4). Os nomes dos campos são os do exemplo canônico
 * `contracts/events/video.uploaded.json`.
 */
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
		/** Chave de roteamento a que a fila `video.process` está ligada. */
		const val ROUTING_KEY = "video.uploaded"
	}
}
