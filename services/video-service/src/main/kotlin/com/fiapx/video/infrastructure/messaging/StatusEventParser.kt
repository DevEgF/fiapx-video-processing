package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.ProcessingCompleted
import com.fiapx.video.domain.ProcessingFailed
import com.fiapx.video.domain.ProcessingFailureReported
import com.fiapx.video.domain.ProcessingStarted
import com.fiapx.video.domain.StatusEvent
import tools.jackson.databind.json.JsonMapper

/**
 * Lê as mensagens de `video.status` (contrato 3.4). O tipo do evento vem da chave de roteamento que o broker entregou
 * (`video.processing.started`, `.completed`, `.failed`), não do corpo. O leitor é tolerante: exige só o que a transição usa
 * (`videoId`; `zipKey` e `frameCount` no `completed`); `reason` ausente ou em branco vira o texto padrão; o resto é ignorado.
 * Defeito num campo exigido, ou chave inesperada, é [MalformedMessageException].
 */
class StatusEventParser(private val jsonMapper: JsonMapper) {

	fun parse(routingKey: String?, body: ByteArray): StatusEvent {
		if (routingKey !in KNOWN_KEYS) throw MalformedMessageException("chave de roteamento inesperada: $routingKey")
		val fields = MessageFields.of(jsonMapper, body)
		val videoId = fields.uuid("videoId")
		val eventId = fields.optionalUuid("eventId")
		return when (routingKey) {
			STARTED -> ProcessingStarted(videoId, eventId)
			COMPLETED -> ProcessingCompleted(videoId, fields.text("zipKey", MAX_ZIP_KEY_LENGTH), fields.int("frameCount"), eventId)
			else -> ProcessingFailureReported(videoId, fields.optionalText("reason") ?: ProcessingFailureReported.DEFAULT_REASON, eventId)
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
