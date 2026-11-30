package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.OutboxRelay
import org.slf4j.LoggerFactory
import org.springframework.scheduling.annotation.Scheduled

/** Chama o relé a cada `app.outbox.poll-interval`, com espera fixa entre o fim de uma rodada e o começo da próxima. */
class OutboxScheduler(private val relay: OutboxRelay, private val batchSize: Int) {

	@Scheduled(fixedDelayString = "\${app.outbox.poll-interval:1s}")
	fun poll() {
		try {
			val published = relay.publishPending(batchSize)
			if (published > 0) log.debug("outbox.published count={}", published)
		} catch (failure: Exception) {
			// Banco indisponível, por exemplo: a próxima rodada tenta de novo.
			log.warn("outbox.poll_failed reason={}", failure.message)
		}
	}

	private companion object {
		val log = LoggerFactory.getLogger(OutboxScheduler::class.java)
	}
}
