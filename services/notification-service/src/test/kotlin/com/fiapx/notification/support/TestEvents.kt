package com.fiapx.notification.support

import com.fiapx.notification.domain.ProcessingFailed
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

/** Eventos de teste: o exemplo canônico do contrato e variações com ids próprios. */
object TestEvents {

	private val json = JsonMapper.builder().build()

	/** O exemplo canônico `contracts/events/video.processing.failed.json`, lido do repositório. */
	val canonicalText: String = RepositoryRoot.text("contracts/events/video.processing.failed.json")

	/** Um evento válido com ids e e-mail únicos (o banco e as filas dos testes são compartilhados). */
	fun failed(
		videoId: UUID = UUID.randomUUID(),
		userEmail: String = TestData.uniqueEmail(),
		originalFilename: String = "aula-01.mp4",
		reason: String = "O arquivo enviado não é um vídeo válido ou está corrompido.",
		occurredAt: Instant = Instant.parse("2026-11-23T14:06:03.250Z"),
		eventId: UUID = UUID.randomUUID(),
	) = ProcessingFailed(eventId, occurredAt, videoId, UUID.randomUUID(), userEmail, originalFilename, reason)

	/** O JSON do contrato para o evento. */
	fun payload(event: ProcessingFailed): String = json.writeValueAsString(
		linkedMapOf(
			"eventId" to event.eventId.toString(),
			"occurredAt" to event.occurredAt.toString(),
			"videoId" to event.videoId.toString(),
			"userId" to event.userId.toString(),
			"userEmail" to event.userEmail,
			"originalFilename" to event.originalFilename,
			"reason" to event.reason,
		),
	)
}
