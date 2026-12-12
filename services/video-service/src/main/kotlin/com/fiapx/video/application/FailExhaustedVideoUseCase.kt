package com.fiapx.video.application

import com.fiapx.video.domain.TransitionResult
import com.fiapx.video.domain.VideoRepository
import java.time.Clock
import java.util.UUID

/**
 * Mensagem morta (`video.process.dlq`): o worker esgotou as entregas de um `video.uploaded`. O vídeo vira `FAILED` e o
 * evento `video.processing.failed` entra no outbox **na mesma transação** (o repositório garante); o relé o leva ao
 * `video.notification`. Vídeo já em estado final: nada muda e nada é publicado.
 */
class FailExhaustedVideoUseCase(
	private val videos: VideoRepository,
	private val clock: Clock,
	private val idGenerator: () -> UUID = UUID::randomUUID,
) {

	fun fail(videoId: UUID): TransitionResult = videos.failWithNotification(videoId, REASON, idGenerator(), now(clock))

	companion object {
		/** Motivo mostrado ao usuário e enviado na notificação. */
		const val REASON = "tentativas de processamento esgotadas"
	}
}
