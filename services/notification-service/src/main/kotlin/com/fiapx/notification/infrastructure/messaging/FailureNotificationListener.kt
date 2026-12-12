package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.application.NotifyFailureUseCase
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener

/**
 * Consumidor de `video.notification`: um `video.processing.failed` por mensagem. Duas réplicas possíveis, `concurrency` 2.
 *
 * Desfecho de cada mensagem:
 * - e-mail enviado, ou já enviado antes para o vídeo: confirmada;
 * - corpo malformado: ERROR (só o motivo) e rejeitada sem voltar à fila: vai para `video.notification.dlq`;
 * - servidor de e-mail ou banco fora: tentativas locais e, esgotadas, volta à fila (ver [MessageRetry]); depois de 3
 *   entregas no total a fila a leva para `video.notification.dlq`;
 * - falha que repetir não conserta (autenticação, endereço recusado, defeito): ERROR e rejeitada sem voltar à fila.
 */
class FailureNotificationListener(
	private val parser: ProcessingFailedParser,
	private val useCase: NotifyFailureUseCase,
	private val retry: MessageRetry,
) {

	@RabbitListener(queues = [QUEUE], concurrency = "2")
	fun onMessage(message: Message) {
		val event = try {
			parser.parse(message.body)
		} catch (malformed: MalformedMessageException) {
			// Só o motivo: o corpo de uma mensagem inválida (com e-mail de usuário) não vai para o log.
			log.error("notification.malformed messageId={} reason={}", message.messageProperties.messageId, malformed.message)
			throw AmqpRejectAndDontRequeueException("mensagem malformada: ${malformed.message}", malformed)
		}
		retry.run("notification videoId=${event.videoId}") { useCase.notify(event) }
	}

	companion object {
		const val QUEUE = "video.notification"
		private val log = LoggerFactory.getLogger(FailureNotificationListener::class.java)
	}
}
