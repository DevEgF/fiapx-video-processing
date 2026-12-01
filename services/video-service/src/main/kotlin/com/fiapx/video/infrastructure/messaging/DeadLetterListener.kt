package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.FailExhaustedVideoUseCase
import com.fiapx.video.domain.TransitionResult
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener

/**
 * Consumidor de `video.process.dlq`: o `video.uploaded` original que o worker não conseguiu processar (3 entregas sem
 * sucesso, `x-death` com `delivery_limit`) ou rejeitou por ser malformado (`rejected`). `concurrency` 1.
 *
 * Desfecho de cada mensagem:
 * - vídeo marcado `FAILED` com o evento no outbox (uma transação): confirmada;
 * - vídeo já em estado final (o worker o concluiu ou falhou antes, ou a mensagem veio duas vezes): confirmada, sem publicar nada;
 * - `videoId` desconhecido: WARN e confirmada;
 * - corpo ilegível ou sem `videoId`: ERROR e rejeitada sem voltar à fila (a fila não tem mais para onde ir);
 * - banco fora: tentativas locais e, esgotadas, volta à fila ([MessageRetry]).
 */
class DeadLetterListener(
	private val parser: DeadLetterParser,
	private val useCase: FailExhaustedVideoUseCase,
	private val retry: MessageRetry,
) {

	@RabbitListener(queues = [QUEUE], concurrency = "1")
	fun onMessage(message: Message) {
		val videoId = try {
			parser.videoIdOf(message.body)
		} catch (malformed: MalformedMessageException) {
			log.error(
				"deadletter.malformed messageId={} deathReason={} reason={}",
				message.messageProperties.messageId, deathReason(message), malformed.message,
			)
			throw AmqpRejectAndDontRequeueException("mensagem morta malformada: ${malformed.message}", malformed)
		}
		when (retry.run("deadletter videoId=$videoId") { useCase.fail(videoId) }) {
			TransitionResult.APPLIED -> log.info("deadletter.failed videoId={} deathReason={}", videoId, deathReason(message))
			TransitionResult.IGNORED -> log.info("deadletter.ignored videoId={} (o vídeo já está em estado final)", videoId)
			TransitionResult.NOT_FOUND -> log.warn("deadletter.unknown-video videoId={} deathReason={}", videoId, deathReason(message))
		}
	}

	/** O motivo que o broker registrou no cabeçalho `x-death` (`delivery_limit`, `rejected`...). */
	private fun deathReason(message: Message): String {
		val deaths = message.messageProperties.getHeader<Any>("x-death") as? List<*> ?: return "desconhecido"
		val first = deaths.firstOrNull() as? Map<*, *> ?: return "desconhecido"
		return first["reason"]?.toString() ?: "desconhecido"
	}

	companion object {
		const val QUEUE = "video.process.dlq"
		private val log = LoggerFactory.getLogger(DeadLetterListener::class.java)
	}
}
