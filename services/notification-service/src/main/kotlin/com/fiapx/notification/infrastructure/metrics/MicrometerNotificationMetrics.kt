package com.fiapx.notification.infrastructure.metrics

import com.fiapx.notification.application.NotificationMetrics
import com.fiapx.notification.application.NotificationResult
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry

/**
 * `fiapx_notifications_sent_total{result}`. As três séries nascem em zero na subida, para `increase()` devolver dado antes do
 * primeiro aviso de cada tipo. O rótulo `result` tem só três valores fixos; nada de vídeo, usuário ou e-mail.
 */
class MicrometerNotificationMetrics(registry: MeterRegistry) : NotificationMetrics {

	private val counters: Map<NotificationResult, Counter> = NotificationResult.entries.associateWith {
		Counter.builder("fiapx.notifications.sent")
			.description("Avisos de falha tratados, por desfecho")
			.tag("result", it.label)
			.register(registry)
	}

	override fun notified(result: NotificationResult) = counters.getValue(result).increment()
}
