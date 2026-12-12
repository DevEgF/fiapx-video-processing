package com.fiapx.notification.application

import com.fiapx.notification.domain.EmailSender
import com.fiapx.notification.domain.Notification
import com.fiapx.notification.domain.NotificationRepository
import com.fiapx.notification.domain.NotificationType
import com.fiapx.notification.domain.ProcessingFailed
import org.slf4j.LoggerFactory
import java.time.Clock

/**
 * Avisa o usuário de que o vídeo falhou: um e-mail por vídeo, mesmo que o evento chegue duas vezes ou venha dos dois
 * publicadores (o worker e o video-service). Quem garante é o repositório: grava a linha (única por vídeo e tipo), envia
 * e confirma numa só transação. Falha do envio sobe como exceção e não deixa linha.
 */
class NotifyFailureUseCase(
	private val notifications: NotificationRepository,
	private val composer: FailureEmailComposer,
	private val sender: EmailSender,
	private val clock: Clock,
	private val metrics: NotificationMetrics = NotificationMetrics.NONE,
) {

	fun notify(event: ProcessingFailed) {
		val email = composer.compose(event)
		val notification = Notification(event.videoId, NotificationType.PROCESSING_FAILED, email.to, clock.instant())
		val sent = try {
			notifications.sendOnce(notification) { sender.send(email) }
		} catch (failure: Exception) {
			metrics.notified(NotificationResult.FAILED)
			throw failure
		}
		if (sent) {
			metrics.notified(NotificationResult.SENT)
			log.info("notification.sent videoId={} eventId={}", event.videoId, event.eventId)
		} else {
			metrics.notified(NotificationResult.DUPLICATE)
			log.info("notification.duplicate videoId={} eventId={}", event.videoId, event.eventId)
		}
	}

	private companion object {
		val log = LoggerFactory.getLogger(NotifyFailureUseCase::class.java)
	}
}
