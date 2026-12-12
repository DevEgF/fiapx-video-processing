package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Uma linha do outbox: o evento já serializado, à espera de ir para o broker. */
data class OutboxEntry(val id: UUID, val routingKey: String, val payload: String, val createdAt: Instant)

/** O que fazer com uma linha do outbox depois de tentar publicá-la. */
enum class RelayOutcome {
	/** Publicada e confirmada: marcar `published_at`. */
	PUBLISHED,

	/** O broker recusou esta linha: ela continua pendente e o lote segue para a próxima. */
	SKIPPED,

	/** O broker inteiro está com problema: a linha continua pendente e o lote para. */
	STOP,
}

/** Porta do outbox no banco. */
interface OutboxStore {

	/**
	 * Numa única transação, trava (`FOR UPDATE SKIP LOCKED`) até [batchSize] linhas pendentes, na ordem de
	 * `created_at`, e entrega cada uma a [relay]. Conforme o [RelayOutcome]: `PUBLISHED` marca a linha como publicada;
	 * `SKIPPED` a deixa pendente e segue; `STOP` a deixa pendente e encerra o lote. Se [relay] lança, a transação
	 * inteira é desfeita e todas as linhas continuam pendentes. Devolve quantas foram marcadas.
	 */
	fun relayPending(batchSize: Int, relay: (OutboxEntry) -> RelayOutcome): Int
}

/** Porta do broker: leva uma linha do outbox ao RabbitMQ. */
interface OutboxPublisher {

	/**
	 * Publica na exchange com a chave de roteamento da linha e só volta quando o broker confirmou.
	 * Lança [PublishFailedException] se não houve confirmação positiva, sem devolução por falta de rota.
	 */
	fun publish(entry: OutboxEntry)
}
