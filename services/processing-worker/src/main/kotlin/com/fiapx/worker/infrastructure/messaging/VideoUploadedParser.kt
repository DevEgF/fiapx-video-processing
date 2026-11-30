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

/** Lê o corpo de `video.process` (contrato 3.4). Campos desconhecidos são ignorados; qualquer defeito é [MalformedMessageException]. */
class VideoUploadedParser(private val jsonMapper: JsonMapper) {

	fun parse(body: ByteArray): VideoUploaded {
		val root = try {
			jsonMapper.readTree(body)
		} catch (failure: JacksonException) {
			throw MalformedMessageException("o corpo não é JSON", failure)
		}
		if (root == null || !root.isObject) throw MalformedMessageException("o corpo não é um objeto JSON")
		try {
			return VideoUploaded(
				eventId = UUID.fromString(text(root, "eventId")),
				occurredAt = Instant.parse(text(root, "occurredAt")),
				videoId = UUID.fromString(text(root, "videoId")),
				userId = UUID.fromString(text(root, "userId")),
				userEmail = text(root, "userEmail"),
				originalFilename = text(root, "originalFilename"),
				storageKey = text(root, "storageKey"),
			)
		} catch (failure: IllegalArgumentException) {
			throw MalformedMessageException("campo com formato inválido", failure)
		} catch (failure: DateTimeException) {
			throw MalformedMessageException("campo de data inválido", failure)
		}
	}

	private fun text(root: JsonNode, field: String): String {
		val node = root.get(field)
		if (node == null || !node.isString || node.stringValue().isBlank()) {
			throw MalformedMessageException("campo ausente ou vazio: $field")
		}
		return node.stringValue()
	}
}
