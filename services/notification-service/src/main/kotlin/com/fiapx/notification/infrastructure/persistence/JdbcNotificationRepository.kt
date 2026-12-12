package com.fiapx.notification.infrastructure.persistence

import com.fiapx.notification.domain.Notification
import com.fiapx.notification.domain.NotificationRepository
import com.fiapx.notification.infrastructure.LogSafety
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID

/**
 * [NotificationRepository] em SQL puro. A trava de "um e-mail por vídeo" é o `INSERT ... ON CONFLICT DO NOTHING` sobre
 * `UNIQUE (video_id, type)`: se outra transação já inseriu a mesma chave sem confirmar, o PostgreSQL faz esta esperar o
 * desfecho dela; confirmada, não insere nada (já enviado); desfeita, insere (ninguém enviou).
 *
 * Depois que o envio retornou, **nada** pode causar outro envio: se a transação falhar nesse ponto (a conexão caiu, o commit
 * falhou), a linha é gravada de novo em transação nova, só o `INSERT`, com as esperas de [recordDelays]; se nem isso
 * funcionar, o ERROR `notification.sent-unrecorded` registra o vídeo e o resultado é "enviado" (a mensagem é confirmada: devolvê-la
 * à fila reenviaria com certeza, enquanto sem a linha só há risco de duplicata se outro evento do mesmo vídeo chegar).
 */
class JdbcNotificationRepository(
	private val jdbc: JdbcClient,
	private val transactions: TransactionTemplate,
	private val recordDelays: List<Duration> = emptyList(),
	private val sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) : NotificationRepository {

	override fun sendOnce(notification: Notification, send: () -> Unit): Boolean {
		var sendReturned = false
		try {
			return checkNotNull(
				transactions.execute {
					if (insert(notification) == 0) {
						false
					} else {
						// Uma exceção do envio desfaz a transação inteira: nenhuma linha fica para um e-mail que não saiu.
						send()
						sendReturned = true
						true
					}
				},
			)
		} catch (failure: Exception) {
			if (!sendReturned) throw failure
			log.warn("notification.commit-failed videoId={} reason={}", notification.videoId, LogSafety.mask(failure.toString()))
			record(notification)
			return true
		}
	}

	/** O e-mail já saiu: grava a linha em transação nova, com tentativas curtas; sem sucesso, registra e segue. */
	private fun record(notification: Notification) {
		var lastFailure: Exception? = null
		for (attempt in 0..recordDelays.size) {
			if (attempt > 0) {
				try {
					sleeper(recordDelays[attempt - 1])
				} catch (interrupted: InterruptedException) {
					Thread.currentThread().interrupt()
					break
				}
			}
			try {
				transactions.executeWithoutResult { insert(notification) }
				return
			} catch (failure: Exception) {
				lastFailure = failure
			}
		}
		val safe = lastFailure?.let { LogSafety.safe(it) }
		log.error("notification.sent-unrecorded videoId={} reason={}", notification.videoId, safe?.toString(), safe)
	}

	private fun insert(notification: Notification): Int = jdbc.sql(
		"""
		INSERT INTO notifications (id, video_id, type, recipient, status, sent_at)
		VALUES (?, ?, ?, ?, 'SENT', ?)
		ON CONFLICT (video_id, type) DO NOTHING
		""",
	)
		.params(UUID.randomUUID(), notification.videoId, notification.type.name, notification.recipient, Timestamp.from(notification.sentAt))
		.update()

	private companion object {
		val log = LoggerFactory.getLogger(JdbcNotificationRepository::class.java)
	}
}
