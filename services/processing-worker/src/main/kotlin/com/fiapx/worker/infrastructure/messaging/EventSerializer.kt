package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.domain.ProcessingCompleted
import com.fiapx.worker.domain.ProcessingEvent
import com.fiapx.worker.domain.ProcessingFailed
import com.fiapx.worker.domain.ProcessingStarted
import tools.jackson.databind.json.JsonMapper
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Serializa cada evento nos campos do contrato (`contracts/events/video.processing.*.json`), um a um, sem depender da
 * configuração do mapper nem do módulo Kotlin. A data sai em ISO-8601 UTC com milissegundos.
 */
class EventSerializer(private val jsonMapper: JsonMapper) {

	fun serialize(event: ProcessingEvent): String {
		val fields = linkedMapOf<String, Any>(
			"eventId" to event.eventId.toString(),
			"occurredAt" to TIMESTAMP.format(event.occurredAt),
			"videoId" to event.videoId.toString(),
		)
		when (event) {
			is ProcessingStarted -> Unit
			is ProcessingCompleted -> {
				fields["userId"] = event.userId.toString()
				fields["userEmail"] = event.userEmail
				fields["originalFilename"] = event.originalFilename
				fields["zipKey"] = event.zipKey
				fields["frameCount"] = event.frameCount
				fields["zipSizeBytes"] = event.zipSizeBytes
				fields["durationMs"] = event.durationMs
			}
			is ProcessingFailed -> {
				fields["userId"] = event.userId.toString()
				fields["userEmail"] = event.userEmail
				fields["originalFilename"] = event.originalFilename
				fields["reason"] = event.reason
			}
		}
		return jsonMapper.writeValueAsString(fields)
	}

	private companion object {
		val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
	}
}
