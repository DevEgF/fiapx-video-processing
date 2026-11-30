package com.fiapx.video.domain

import java.time.Instant
import java.util.UUID

/** Porta de persistência dos vídeos. */
interface VideoRepository {

	/**
	 * Grava o vídeo `QUEUED` e a linha de outbox do [event] **na mesma transação**: ou os dois entram, ou
	 * nenhum. É isso que garante que um pedido aceito nunca fica sem o evento que o leva ao processamento.
	 */
	fun addQueued(video: Video, event: VideoUploaded)

	/** O vídeo, só se for do dono; vídeo de outro usuário é igual a vídeo inexistente. */
	fun findByIdAndOwner(id: UUID, ownerId: UUID): Video?

	/** Vídeos do dono, `created_at` decrescente (desempate por `id`); [page] a partir de 0. */
	fun findByOwner(ownerId: UUID, status: VideoStatus?, page: Int, size: Int): VideoPage

	/**
	 * Aplica [transition] ao vídeo [videoId] com **uma atualização condicional ao estado de origem** (`WHERE status IN
	 * (...)`), atômica no banco: as réplicas tratam `video.status` em paralelo, e ler, decidir em memória e gravar por
	 * cima deixaria um `started` atrasado sobrescrever um `completed`. Nenhuma linha afetada é a transição ignorada
	 * (e, então, `updated_at` não muda). [at] é o novo `updated_at`.
	 */
	fun applyTransition(videoId: UUID, transition: StatusTransition, at: Instant): TransitionResult

	/**
	 * Mensagem morta: **numa única transação**, marca o vídeo `FAILED` com o motivo [reason] e grava a linha de outbox
	 * `video.processing.failed` (`userId`, `userEmail` e `originalFilename` lidos do banco). Se o vídeo já está num
	 * estado final, nada muda e nada é gravado. Se a gravação do outbox falha, o estado do vídeo não muda.
	 */
	fun failWithNotification(videoId: UUID, reason: String, eventId: UUID, at: Instant): TransitionResult
}
