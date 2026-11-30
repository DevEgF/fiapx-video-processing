package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.ProcessingCompleted
import com.fiapx.video.domain.ProcessingFailed
import com.fiapx.video.domain.ProcessingStarted
import com.fiapx.video.domain.StatusEvent
import tools.jackson.databind.json.JsonMapper

/**
 * Lê as mensagens de `video.status` (contrato 3.4). O tipo do evento vem da chave de roteamento que o broker entregou
 * (`video.processing.started`, `.completed`, `.failed`), não do corpo. Campos desconhecidos são ignorados; qualquer
 * defeito, ou uma chave inesperada, é [MalformedMessageException].
 */
class StatusEventParser(private val jsonMapper: JsonMapper) {

	fun parse(routingKey: String?, body: ByteArray): StatusEvent {
		if (routingKey !in KNOWN_KEYS) throw MalformedMessageException("chave de roteamento inesperada: $routingKey")
		val fields = MessageFields.of(jsonMapper, body)
		val eventId = fields.uuid("eventId")
		val occurredAt = fields.instant("occurredAt")
		val videoId = fields.uuid("videoId")
		return when (routingKey) {
			STARTED -> ProcessingStarted(eventId, occurredAt, videoId)
			COMPLETED -> ProcessingCompleted(
				eventId = eventId,
				occurredAt = occurredAt,
				videoId = videoId,
				userId = fields.uuid("userId"),
				userEmail = fields.text("userEmail"),
				originalFilename = fields.text("originalFilename"),
				zipKey = fields.text("zipKey", MAX_ZIP_KEY_LENGTH),
				frameCount = fields.int("frameCount"),
				zipSizeBytes = fields.long("zipSizeBytes"),
				durationMs = fields.long("durationMs"),
			)
			else -> ProcessingFailed(
				eventId = eventId,
				occurredAt = occurredAt,
				videoId = videoId,
				userId = fields.uuid("userId"),
				userEmail = fields.text("userEmail"),
				originalFilename = fields.text("originalFilename"),
				reason = fields.text("reason"),
			)
		}
	}

	private companion object {
		const val STARTED = "video.processing.started"
		const val COMPLETED = "video.processing.completed"
		const val FAILED = ProcessingFailed.ROUTING_KEY
		val KNOWN_KEYS = setOf(STARTED, COMPLETED, FAILED)

		/** Tamanho da coluna `zip_key`. */
		const val MAX_ZIP_KEY_LENGTH = 400
	}
}
