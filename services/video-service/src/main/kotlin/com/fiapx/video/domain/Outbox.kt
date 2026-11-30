package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Uma linha do outbox: o evento já serializado, à espera de ir para o broker. */
data class OutboxEntry(val id: UUID, val routingKey: String, val payload: String, val createdAt: Instant)

/** Porta do outbox no banco. */
interface OutboxStore {

	/**
	 * Numa única transação, trava (`FOR UPDATE SKIP LOCKED`) até [batchSize] linhas pendentes, na ordem de
	 * `created_at`, e entrega cada uma a [relay]. Se [relay] devolve `true`, a linha é marcada como publicada;
	 * se devolve `false`, a linha continua pendente e o lote para ali. Se [relay] lança, a transação inteira é
	 * desfeita e todas as linhas continuam pendentes. Devolve quantas foram marcadas.
	 */
	fun relayPending(batchSize: Int, relay: (OutboxEntry) -> Boolean): Int
}

/** Porta do broker: leva uma linha do outbox ao RabbitMQ. */
interface OutboxPublisher {

	/**
	 * Publica na exchange com a chave de roteamento da linha e só volta quando o broker confirmou.
	 * Lança [PublishFailedException] se não houve confirmação positiva, sem devolução por falta de rota.
	 */
	fun publish(entry: OutboxEntry)
}
