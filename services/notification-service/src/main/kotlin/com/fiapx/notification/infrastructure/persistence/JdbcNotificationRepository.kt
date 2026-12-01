package com.fiapx.notification.infrastructure.persistence

import com.fiapx.notification.domain.Notification
import com.fiapx.notification.domain.NotificationRepository
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.util.UUID

/**
 * [NotificationRepository] em SQL puro. A trava de "um e-mail por vídeo" é o `INSERT ... ON CONFLICT DO NOTHING` sobre
 * `UNIQUE (video_id, type)`: se outra transação já inseriu a mesma chave sem confirmar, o PostgreSQL faz esta esperar o
 * desfecho dela; confirmada, não insere nada (já enviado); desfeita, insere (ninguém enviou).
 */
class JdbcNotificationRepository(
	private val jdbc: JdbcClient,
	private val transactions: TransactionTemplate,
) : NotificationRepository {

	override fun sendOnce(notification: Notification, send: () -> Unit): Boolean =
		checkNotNull(
			transactions.execute {
				val inserted = jdbc.sql(
					"""
					INSERT INTO notifications (id, video_id, type, recipient, status, sent_at)
					VALUES (?, ?, ?, ?, 'SENT', ?)
					ON CONFLICT (video_id, type) DO NOTHING
					""",
				)
					.params(UUID.randomUUID(), notification.videoId, notification.type.name, notification.recipient, Timestamp.from(notification.sentAt))
					.update()
				if (inserted == 0) {
					false
				} else {
					// Uma exceção aqui desfaz a transação inteira: nenhuma linha fica para um e-mail que não saiu.
					send()
					true
				}
			},
		)
}
