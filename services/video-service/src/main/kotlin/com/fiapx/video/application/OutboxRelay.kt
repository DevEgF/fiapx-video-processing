package com.fiapx.video.application

import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import org.slf4j.LoggerFactory

/**
 * Leva as linhas pendentes do outbox ao RabbitMQ. Uma linha só é marcada como publicada depois da
 * confirmação do broker; qualquer falha (conexão, confirmação negativa, prazo, mensagem sem rota) a deixa
 * pendente e interrompe o lote, sem lançar para quem agenda. O resultado é "pelo menos uma vez": uma queda
 * entre a confirmação e a marcação publica a linha de novo, e o consumidor é idempotente. Perder, nunca.
 */
class OutboxRelay(private val store: OutboxStore, private val publisher: OutboxPublisher) {

	/** Devolve quantas linhas foram publicadas e marcadas. */
	fun publishPending(batchSize: Int = DEFAULT_BATCH_SIZE): Int = store.relayPending(batchSize) { entry ->
		try {
			publisher.publish(entry)
			true
		} catch (failure: Exception) {
			log.warn("outbox.publish_failed eventId={} routingKey={} reason={}", entry.id, entry.routingKey, failure.message)
			false
		}
	}

	companion object {
		const val DEFAULT_BATCH_SIZE = 50
		private val log = LoggerFactory.getLogger(OutboxRelay::class.java)
	}
}
