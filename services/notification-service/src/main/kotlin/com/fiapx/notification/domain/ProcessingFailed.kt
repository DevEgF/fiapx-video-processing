package com.fiapx.notification.domain

import java.time.Instant
import java.util.UUID

/**
 * `video.processing.failed` completo (contrato 3.4). Chega de dois publicadores, com a mesma forma: o worker (com um
 * `reason` próprio) e o video-service, quando as entregas de uma mensagem de processamento se esgotam.
 */
data class ProcessingFailed(
	val eventId: UUID,
	val occurredAt: Instant,
	val videoId: UUID,
	val userId: UUID,
	val userEmail: String,
	val originalFilename: String,
	val reason: String,
)
