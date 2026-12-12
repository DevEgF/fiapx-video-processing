package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.ProcessingFailed
import com.fiapx.video.domain.VideoUploaded
import tools.jackson.databind.json.JsonMapper
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Serializa o evento nos campos do contrato (`contracts/events/video.uploaded.json` e `video.processing.failed.json`), um a um, sem depender da
 * configuração do mapper nem do módulo Kotlin. A data sai em ISO-8601 UTC com milissegundos. A ordem dos campos
 * e os espaços do JSON publicado não fazem parte do contrato: o payload é guardado como JSONB e lido de volta
 * como texto, então o que vai ao broker é a forma que o banco devolve.
 */
class OutboxEventSerializer(private val jsonMapper: JsonMapper) {

	fun serialize(event: VideoUploaded): String = jsonMapper.writeValueAsString(
		linkedMapOf(
			"eventId" to event.eventId.toString(),
			"occurredAt" to TIMESTAMP.format(event.occurredAt),
			"videoId" to event.videoId.toString(),
			"userId" to event.userId.toString(),
			"userEmail" to event.userEmail,
			"originalFilename" to event.originalFilename,
			"storageKey" to event.storageKey,
		),
	)

	fun serialize(event: ProcessingFailed): String = jsonMapper.writeValueAsString(
		linkedMapOf(
			"eventId" to event.eventId.toString(),
			"occurredAt" to TIMESTAMP.format(event.occurredAt),
			"videoId" to event.videoId.toString(),
			"userId" to event.userId.toString(),
			"userEmail" to event.userEmail,
			"originalFilename" to event.originalFilename,
			"reason" to event.reason,
		),
	)

	private companion object {
		val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
	}
}
