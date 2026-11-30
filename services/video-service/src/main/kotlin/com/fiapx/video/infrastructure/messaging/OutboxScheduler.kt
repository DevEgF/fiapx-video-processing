package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.OutboxRelay
import org.slf4j.LoggerFactory

/**
 * Uma rodada do relé. O intervalo entre rodadas vem de `app.outbox.poll-interval` ([OutboxProperties]), registrado
 * em `WiringConfiguration`. Nenhuma exceção escapa: uma rodada que falha (banco indisponível, por exemplo) não
 * pode matar o agendamento, a próxima tenta de novo.
 */
class OutboxScheduler(private val relay: OutboxRelay, private val batchSize: Int) {

	fun poll() {
		try {
			val published = relay.publishPending(batchSize)
			if (published > 0) log.debug("outbox.published count={}", published)
		} catch (failure: Exception) {
			log.warn("outbox.poll_failed", failure)
		}
	}

	private companion object {
		val log = LoggerFactory.getLogger(OutboxScheduler::class.java)
	}
}
