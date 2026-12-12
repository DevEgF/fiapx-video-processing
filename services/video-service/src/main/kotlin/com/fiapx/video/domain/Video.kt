package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Estados do vídeo (contrato, seção 3.3): `QUEUED` → `PROCESSING` → `COMPLETED` ou `FAILED`; os dois últimos são finais. */
enum class VideoStatus { QUEUED, PROCESSING, COMPLETED, FAILED }

/**
 * Uma mudança de estado do vídeo e a regra que a governa (contrato, seção 3.3): só vale se o vídeo está num dos
 * estados de [allowedFrom]; evento repetido, atrasado ou depois de um estado final é ignorado. Ir direto de `QUEUED`
 * a um estado final é aceito, porque os eventos podem chegar fora de ordem.
 *
 * Esta é a única fonte da regra: [Video] a aplica em memória e o repositório a aplica no banco, como atualização
 * condicional ao estado de origem (é isso que a torna correta com duas réplicas tratando eventos ao mesmo tempo).
 */
sealed class StatusTransition(val target: VideoStatus, val allowedFrom: Set<VideoStatus>) {

	/** `video.processing.started`. */
	data object Started : StatusTransition(VideoStatus.PROCESSING, setOf(VideoStatus.QUEUED))

	/** `video.processing.completed`. */
	data class Completed(val zipKey: String, val frameCount: Int) :
		StatusTransition(VideoStatus.COMPLETED, setOf(VideoStatus.QUEUED, VideoStatus.PROCESSING))

	/** `video.processing.failed`; o motivo é guardado cortado em [MAX_REASON_LENGTH] caracteres e sem o caractere NUL. */
	class Failed(reason: String) : StatusTransition(VideoStatus.FAILED, setOf(VideoStatus.QUEUED, VideoStatus.PROCESSING)) {
		val reason: String = normalize(reason)
	}

	companion object {
		/** Tamanho da coluna `error_message`. */
		const val MAX_REASON_LENGTH = 500

		/** Corta em pontos de código (nunca no meio de um par substituto); o PostgreSQL não aceita NUL em texto. */
		private fun normalize(reason: String): String {
			val clean = reason.replace("\u0000", "")
			if (clean.codePointCount(0, clean.length) <= MAX_REASON_LENGTH) return clean
			return clean.substring(0, clean.offsetByCodePoints(0, MAX_REASON_LENGTH))
		}
	}
}

/** Resultado de aplicar uma [StatusTransition]. */
enum class TransitionResult {
	/** O vídeo mudou de estado. */
	APPLIED,

	/** O vídeo existe, mas a transição não vale no estado em que ele está; nada mudou. */
	IGNORED,

	/** Não existe vídeo com esse id. */
	NOT_FOUND,
}

/** Usuário que fez a requisição, extraído do JWT (`sub` e `email`). */
data class AuthenticatedUser(val id: UUID, val email: String)

/**
 * Vídeo enviado. [originalFilename] é só dado de exibição (já sem componentes de caminho); a chave
 * do objeto, [storageKey], nunca contém o nome original.
 */
class Video(
	val id: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val sizeBytes: Long,
	val storageKey: String,
	status: VideoStatus,
	val createdAt: Instant,
	updatedAt: Instant,
	zipKey: String? = null,
	frameCount: Int? = null,
	errorMessage: String? = null,
) {
	var status: VideoStatus = status
		private set
	var updatedAt: Instant = updatedAt
		private set
	var zipKey: String? = zipKey
		private set
	var frameCount: Int? = frameCount
		private set
	var errorMessage: String? = errorMessage
		private set

	/** `started`: `QUEUED` → `PROCESSING`. Devolve `false`, sem mudar nada (nem `updatedAt`), se a transição é ignorada. */
	fun markProcessing(at: Instant = Instant.now()): Boolean = transitionTo(StatusTransition.Started, at)

	/** `completed`: guarda o zip e a contagem de frames. `false` se o vídeo já está num estado final ou já tem resultado. */
	fun markCompleted(zipKey: String, frameCount: Int, at: Instant = Instant.now()): Boolean =
		transitionTo(StatusTransition.Completed(zipKey, frameCount), at)

	/** `failed`: guarda o motivo (cortado em 500 caracteres). `false` se o vídeo já está num estado final. */
	fun markFailed(reason: String, at: Instant = Instant.now()): Boolean = transitionTo(StatusTransition.Failed(reason), at)

	private fun transitionTo(transition: StatusTransition, at: Instant): Boolean {
		if (status !in transition.allowedFrom) return false
		when (transition) {
			StatusTransition.Started -> Unit
			is StatusTransition.Completed -> {
				zipKey = transition.zipKey
				frameCount = transition.frameCount
			}
			is StatusTransition.Failed -> errorMessage = transition.reason
		}
		status = transition.target
		updatedAt = at
		return true
	}

	// A igualdade é por valor, como a de uma data class: o estado mutável entra na comparação.
	override fun equals(other: Any?): Boolean = this === other || (other is Video &&
		id == other.id && userId == other.userId && userEmail == other.userEmail && originalFilename == other.originalFilename &&
		sizeBytes == other.sizeBytes && storageKey == other.storageKey && status == other.status && createdAt == other.createdAt &&
		updatedAt == other.updatedAt && zipKey == other.zipKey && frameCount == other.frameCount && errorMessage == other.errorMessage)

	override fun hashCode(): Int = id.hashCode()

	override fun toString(): String = "Video(id=$id, status=$status)"
}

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
