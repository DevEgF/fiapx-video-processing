package com.fiapx.video.infrastructure.messaging

import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.ImmediateRequeueAmqpException
import org.springframework.util.ErrorHandler

/**
 * Tratador de erro dos contêineres de escuta. Os consumidores decidem sozinhos o destino de cada mensagem e já registram o
 * motivo ([AmqpRejectAndDontRequeueException] e [ImmediateRequeueAmqpException]), então essas duas passam em silêncio.
 * Qualquer outra exceção que escape de um consumidor é um defeito: ERROR com a pilha e, com
 * `default-requeue-rejected=false`, a mensagem é rejeitada sem voltar à fila (nunca um laço invisível).
 */
class ConsumerErrorHandler : ErrorHandler {

	override fun handleError(failure: Throwable) {
		var cause: Throwable? = failure
		var depth = 0
		while (cause != null && depth++ < MAX_CAUSE_DEPTH) {
			if (cause is AmqpRejectAndDontRequeueException || cause is ImmediateRequeueAmqpException) return
			cause = cause.cause
		}
		log.error("consumer.unexpected", failure)
	}

	private companion object {
		const val MAX_CAUSE_DEPTH = 10
		val log = LoggerFactory.getLogger(ConsumerErrorHandler::class.java)
	}
}
