package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.UpdateVideoStatusUseCase
import com.fiapx.video.domain.TransitionResult
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener

/**
 * Consumidor de `video.status`: os eventos do worker (`started`, `completed`, `failed`) e o `failed` que este serviço
 * mesmo publica para as mensagens mortas, que volta por aqui e é ignorado. Duas réplicas, `concurrency` 2 cada.
 *
 * Desfecho de cada mensagem:
 * - aplicada ou ignorada (evento repetido, atrasado, ou o eco do próprio `failed`): confirmada;
 * - `videoId` desconhecido: WARN e confirmada (descartada; repetir não o cria);
 * - corpo malformado ou chave de roteamento inesperada: ERROR e rejeitada sem voltar à fila;
 * - banco fora: tentativas locais e, esgotadas, volta à fila (ver [MessageRetry]).
 */
class StatusEventsListener(
	private val parser: StatusEventParser,
	private val useCase: UpdateVideoStatusUseCase,
	private val retry: MessageRetry,
) {

	@RabbitListener(queues = [QUEUE], concurrency = "2")
	fun onMessage(message: Message) {
		val routingKey = message.messageProperties.receivedRoutingKey
		val event = try {
			parser.parse(routingKey, message.body)
		} catch (malformed: MalformedMessageException) {
			// Só o motivo: o corpo de uma mensagem inválida não vai para o log.
			log.error("status.malformed routingKey={} messageId={} reason={}", routingKey, message.messageProperties.messageId, malformed.message)
			throw AmqpRejectAndDontRequeueException("mensagem malformada: ${malformed.message}", malformed)
		}
		val result = retry.run("status routingKey=$routingKey videoId=${event.videoId}") { useCase.apply(event) }
		when (result) {
			TransitionResult.APPLIED -> log.info("status.applied routingKey={} videoId={}", routingKey, event.videoId)
			TransitionResult.IGNORED -> log.info("status.ignored routingKey={} videoId={}", routingKey, event.videoId)
			TransitionResult.NOT_FOUND -> log.warn("status.unknown-video routingKey={} videoId={} eventId={}", routingKey, event.videoId, event.eventId)
		}
	}

	companion object {
		const val QUEUE = "video.status"
		private val log = LoggerFactory.getLogger(StatusEventsListener::class.java)
	}
}
