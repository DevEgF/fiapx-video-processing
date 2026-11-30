package com.fiapx.video.domain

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
}
