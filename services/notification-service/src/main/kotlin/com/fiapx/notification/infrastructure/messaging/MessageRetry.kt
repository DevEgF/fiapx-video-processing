package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.infrastructure.LogSafety
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import java.time.Duration

/**
 * A política de falha do consumidor, em um lugar só:
 * - falha transitória (servidor de e-mail ou banco fora, conexão perdida, tempo esgotado; ver [TransientFailures]): uma
 *   tentativa a mais por espera de [delays], na mesma entrega; esgotadas, a mensagem **volta à fila**
 *   ([ImmediateRequeueAmqpException]). Nunca se descarta mensagem por falha transitória;
 * - qualquer outra falha (defeito que repetir não conserta): registrada como ERROR e rejeitada **sem** voltar à fila
 *   ([AmqpRejectAndDontRequeueException]); a fila `video.notification` guarda a mensagem na DLQ.
 * Interrompido durante a espera (desligamento), a mensagem volta à fila.
 */
class MessageRetry(
	private val delays: List<Duration>,
	private val sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) {

	private val attempts = delays.size + 1

	/** Executa [block]; [description] identifica a mensagem nos logs e nas exceções. */
	fun <T> run(description: String, block: () -> T): T {
		for (attempt in 1..attempts) {
			try {
				return block()
			} catch (failure: Exception) {
				if (!TransientFailures.isTransient(failure)) {
					val safe = LogSafety.safe(failure)
					log.error("message.failed {} reason={}", description, safe.toString(), safe)
					throw AmqpRejectAndDontRequeueException("$description: falha sem conserto por nova tentativa", safe)
				}
				if (attempt == attempts) {
					log.warn("message.requeued {} attempts={} reason={}", description, attempts, LogSafety.mask(failure.toString()))
					throw ImmediateRequeueAmqpException("$description: falha transitória depois de $attempts tentativas", LogSafety.safe(failure))
				}
				val delay = delays[attempt - 1]
				log.warn("message.retry {} attempt={} of={} waitMs={} reason={}", description, attempt, attempts, delay.toMillis(), LogSafety.mask(failure.toString()))
				try {
					sleeper(delay)
				} catch (interrupted: InterruptedException) {
					Thread.currentThread().interrupt()
					throw ImmediateRequeueAmqpException("$description: interrompido durante a espera", interrupted)
				}
			}
		}
		error("inalcançável: attempts >= 1")
	}

	private companion object {
		val log = LoggerFactory.getLogger(MessageRetry::class.java)
	}
}
