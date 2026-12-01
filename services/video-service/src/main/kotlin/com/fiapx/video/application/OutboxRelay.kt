package com.fiapx.video.application

import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.PublishFailedException
import com.fiapx.video.domain.RelayOutcome
import org.slf4j.LoggerFactory

/**
 * Leva as linhas pendentes do outbox ao RabbitMQ. Uma linha só é marcada como publicada depois da
 * confirmação positiva do broker, sem devolução por falta de rota; qualquer falha a deixa pendente e nunca lança para
 * quem agenda:
 * - o broker recusou **aquela** linha (confirmação negativa, sem rota): WARN com o `id` e a chave, e o lote **continua**.
 *   Uma linha que nunca consegue ser publicada não trava as seguintes;
 * - o broker inteiro não responde (conexão, prazo de confirmação) ou qualquer falha inesperada: o lote para.
 * O resultado é "pelo menos uma vez": uma queda entre a confirmação e a marcação publica a linha de novo, e o
 * consumidor é idempotente. Perder, nunca.
 */
class OutboxRelay(private val store: OutboxStore, private val publisher: OutboxPublisher) {

	/** Devolve quantas linhas foram publicadas e marcadas. */
	fun publishPending(batchSize: Int = DEFAULT_BATCH_SIZE): Int = store.relayPending(batchSize) { entry ->
		try {
			publisher.publish(entry)
			RelayOutcome.PUBLISHED
		} catch (failure: Exception) {
			log.warn("outbox.publish_failed eventId={} routingKey={} reason={}", entry.id, entry.routingKey, failure.message)
			if (failure is PublishFailedException && failure.rowSpecific) RelayOutcome.SKIPPED else RelayOutcome.STOP
		}
	}

	companion object {
		const val DEFAULT_BATCH_SIZE = 50
		private val log = LoggerFactory.getLogger(OutboxRelay::class.java)
	}
}
