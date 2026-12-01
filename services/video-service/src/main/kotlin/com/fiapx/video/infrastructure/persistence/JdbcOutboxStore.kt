package com.fiapx.video.infrastructure.persistence

import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.RelayOutcome
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * [OutboxStore] no PostgreSQL. O lote inteiro vive numa transação com as linhas travadas por
 * `FOR UPDATE SKIP LOCKED`: dois relés (as duas réplicas do serviço) nunca pegam a mesma linha, e uma queda
 * no meio do lote desfaz a transação e deixa as linhas pendentes.
 */
class JdbcOutboxStore(
	private val jdbc: JdbcClient,
	private val transactions: TransactionTemplate,
	private val clock: Clock,
) : OutboxStore {

	override fun relayPending(batchSize: Int, relay: (OutboxEntry) -> RelayOutcome): Int =
		transactions.execute {
			val pending = jdbc.sql(
				"""
				SELECT id, routing_key, payload::text AS payload, created_at
				FROM outbox
				WHERE published_at IS NULL
				ORDER BY created_at, id
				LIMIT ?
				FOR UPDATE SKIP LOCKED
				""",
			)
				.param(batchSize)
				.query { rs, _ ->
					OutboxEntry(
						id = rs.getObject("id", UUID::class.java),
						routingKey = rs.getString("routing_key"),
						payload = rs.getString("payload"),
						createdAt = rs.getTimestamp("created_at").toInstant(),
					)
				}
				.list()
			var published = 0
			for (entry in pending) {
				when (relay(entry)) {
					RelayOutcome.PUBLISHED -> {
						markPublished(entry.id, Instant.now(clock))
						published++
					}
					RelayOutcome.SKIPPED -> Unit
					RelayOutcome.STOP -> break
				}
			}
			published
		}

	private fun markPublished(id: UUID, at: Instant) {
		jdbc.sql("UPDATE outbox SET published_at = ? WHERE id = ?").params(Timestamp.from(at), id).update()
	}
}
