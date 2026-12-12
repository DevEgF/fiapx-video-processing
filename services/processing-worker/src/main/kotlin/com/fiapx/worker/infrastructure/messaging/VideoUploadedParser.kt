package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.domain.VideoUploaded
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID

/** A mensagem não é um `video.uploaded` válido; repetir a entrega não muda nada. */
class MalformedMessageException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Lê o corpo de `video.process` (contrato 3.4). Campos desconhecidos são ignorados; `storageKey` tem de ser `uploads/{videoId}/source.*`; qualquer defeito é [MalformedMessageException]. */
class VideoUploadedParser(private val jsonMapper: JsonMapper) {

	fun parse(body: ByteArray): VideoUploaded {
		val root = try {
			jsonMapper.readTree(body)
		} catch (failure: JacksonException) {
			throw MalformedMessageException("o corpo não é JSON", failure)
		}
		if (root == null || !root.isObject) throw MalformedMessageException("o corpo não é um objeto JSON")
		try {
			val videoId = uuid(root, "videoId")
			val storageKey = text(root, "storageKey")
			// O worker só lê o que o contrato 3.5 reserva a este vídeo: sem isso, qualquer mensagem na fila faria o
			// worker baixar um objeto de outro usuário e publicar os quadros dele como resultado deste vídeo.
			if (!storageKey.startsWith("uploads/$videoId/source.") || storageKey.contains("..")) {
				throw MalformedMessageException("storageKey fora de uploads/{videoId}/source.*")
			}
			return VideoUploaded(
				eventId = uuid(root, "eventId"),
				occurredAt = Instant.parse(text(root, "occurredAt")),
				videoId = videoId,
				userId = uuid(root, "userId"),
				userEmail = text(root, "userEmail"),
				originalFilename = text(root, "originalFilename"),
				storageKey = storageKey,
			)
		} catch (failure: IllegalArgumentException) {
			throw MalformedMessageException("campo com formato inválido", failure)
		} catch (failure: DateTimeException) {
			throw MalformedMessageException("campo de data inválido", failure)
		}
	}

	/** Só a forma canônica (8-4-4-4-12): `UUID.fromString` aceita também `1-2-3-4-5`. */
	private fun uuid(root: JsonNode, field: String): UUID {
		val value = text(root, field)
		val uuid = UUID.fromString(value)
		if (!uuid.toString().equals(value, ignoreCase = true)) throw MalformedMessageException("campo $field não é um UUID canônico")
		return uuid
	}

	private fun text(root: JsonNode, field: String): String {
		val node = root.get(field)
		if (node == null || !node.isString || node.stringValue().isBlank()) {
			throw MalformedMessageException("campo ausente ou vazio: $field")
		}
		return node.stringValue()
	}
}
