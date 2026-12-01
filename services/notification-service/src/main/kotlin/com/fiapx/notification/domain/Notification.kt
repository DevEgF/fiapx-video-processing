package com.fiapx.notification.domain

import java.time.Instant
import java.util.UUID

/** Tipos de notificação. Cada vídeo recebe no máximo uma de cada tipo (`UNIQUE (video_id, type)`). */
enum class NotificationType { PROCESSING_FAILED }

/** Um e-mail enviado. Só existem notificações enviadas: a linha só fica gravada se o envio deu certo. */
data class Notification(
	val videoId: UUID,
	val type: NotificationType,
	val recipient: String,
	val sentAt: Instant,
)
