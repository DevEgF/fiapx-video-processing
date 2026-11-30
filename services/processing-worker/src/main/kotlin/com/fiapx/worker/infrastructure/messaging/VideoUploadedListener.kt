package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.application.ProcessVideoUseCase
import org.slf4j.LoggerFactory
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.rabbit.annotation.RabbitListener

/**
 * Consumidor de `video.process`. O contêiner de escuta confirma sozinho quando o método retorna e devolve a mensagem
 * à fila quando ele lança (o padrão `default-requeue-rejected=true`):
 * - retorno normal: mensagem confirmada (inclui o caso de `video.processing.failed` já publicado);
 * - [com.fiapx.worker.domain.RetryableProcessingException]: a mensagem volta à fila; no limite de entregas da fila
 *   (`x-delivery-limit`) ela vai para `video.process.dlq`;
 * - mensagem que não é um `video.uploaded` válido: rejeitada **sem** voltar à fila, direto para `video.process.dlq`.
 *
 * `concurrency` vem de `app.worker.concurrency`; o `prefetch` de `spring.rabbitmq.listener.simple.prefetch` (1).
 */
class VideoUploadedListener(
	private val parser: VideoUploadedParser,
	private val useCase: ProcessVideoUseCase,
) {

	@RabbitListener(queues = ["\${app.worker.queue:video.process}"], concurrency = "\${app.worker.concurrency:2}")
	fun onMessage(message: Message) {
		val event = try {
			parser.parse(message.body)
		} catch (malformed: MalformedMessageException) {
			// Só o motivo: o corpo de uma mensagem inválida não vai para o log.
			log.warn("message.malformed reason={} messageId={}", malformed.message, message.messageProperties.messageId)
			throw AmqpRejectAndDontRequeueException("mensagem malformada: ${malformed.message}", malformed)
		}
		log.info("processing.received videoId={} eventId={}", event.videoId, event.eventId)
		useCase.process(event)
		log.info("processing.acknowledged videoId={}", event.videoId)
	}

	private companion object {
		val log = LoggerFactory.getLogger(VideoUploadedListener::class.java)
	}
}
