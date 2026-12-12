package com.fiapx.video.infrastructure.messaging

import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.TransactionTimedOutException
import java.time.Duration

/**
 * A política de falha dos consumidores, em um lugar só:
 * - falha transitória (o banco caiu, a conexão acabou, o tempo esgotou): até [attempts] tentativas na mesma entrega,
 *   esperando [initialDelay], o dobro, e assim por diante até [maxDelay]; esgotadas, a mensagem **volta à fila**
 *   ([ImmediateRequeueAmqpException]). Nunca se descarta mensagem por falha transitória;
 * - qualquer outra falha (defeito que repetir não conserta): registrada como ERROR e rejeitada **sem** voltar à fila
 *   ([AmqpRejectAndDontRequeueException]), para não virar laço.
 * Interrompido durante a espera (desligamento), a mensagem volta à fila.
 */
class MessageRetry(
	private val attempts: Int,
	private val initialDelay: Duration,
	private val maxDelay: Duration,
	private val sleeper: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
) {

	/** Executa [block]; [description] identifica a mensagem nos logs e nas exceções. */
	fun <T> run(description: String, block: () -> T): T {
		var delay = initialDelay
		for (attempt in 1..attempts) {
			try {
				return block()
			} catch (failure: Exception) {
				if (!isTransient(failure)) {
					log.error("message.failed {} reason={}", description, failure.toString(), failure)
					throw AmqpRejectAndDontRequeueException("$description: falha sem conserto por nova tentativa", failure)
				}
				if (attempt == attempts) {
					log.warn("message.requeued {} attempts={} reason={}", description, attempts, failure.toString())
					throw ImmediateRequeueAmqpException("$description: falha transitória depois de $attempts tentativas", failure)
				}
				log.warn("message.retry {} attempt={} of={} waitMs={} reason={}", description, attempt, attempts, delay.toMillis(), failure.toString())
				try {
					sleeper(delay)
				} catch (interrupted: InterruptedException) {
					Thread.currentThread().interrupt()
					throw ImmediateRequeueAmqpException("$description: interrompido durante a espera", interrupted)
				}
				delay = minOf(delay.multipliedBy(2), maxDelay)
			}
		}
		error("inalcançável: attempts >= 1")
	}

	/**
	 * Banco fora, conexão perdida, tempo esgotado: o que outra tentativa pode resolver (a causa pode estar embrulhada). Erro de
	 * uso da transação (estado ilegal, sem transação) é defeito de programação e não é transitório.
	 */
	private fun isTransient(failure: Throwable): Boolean {
		var cause: Throwable? = failure
		var depth = 0
		while (cause != null && depth++ < MAX_CAUSE_DEPTH) {
			if (cause is TransientDataAccessException || cause is DataAccessResourceFailureException ||
				cause is RecoverableDataAccessException || cause is CannotCreateTransactionException ||
				cause is TransactionSystemException || cause is TransactionTimedOutException
			) {
				return true
			}
			cause = cause.cause
		}
		return false
	}

	private companion object {
		const val MAX_CAUSE_DEPTH = 10
		val log = LoggerFactory.getLogger(MessageRetry::class.java)
	}
}
