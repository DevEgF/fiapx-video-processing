package com.fiapx.video.application

import com.fiapx.video.domain.InvalidListingException
import com.fiapx.video.domain.VideoPage
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import java.util.UUID

/** Lista os vídeos do dono, do mais novo para o mais antigo. */
class ListVideosUseCase(private val videos: VideoRepository) {

	/** [size] acima de [MAX_SIZE] é limitado a [MAX_SIZE]; [page] negativo ou [size] menor que 1 é inválido. */
	fun list(ownerId: UUID, status: VideoStatus?, page: Int, size: Int): VideoPage {
		if (page < 0) throw InvalidListingException("A página deve ser 0 ou maior.")
		if (size < 1) throw InvalidListingException("O tamanho da página deve ser 1 ou maior.")
		return videos.findByOwner(ownerId, status, page, minOf(size, MAX_SIZE))
	}

	companion object {
		const val DEFAULT_SIZE = 20
		const val MAX_SIZE = 100
	}
}
