package com.fiapx.video.presentation

import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoPage
import java.time.Instant
import java.util.UUID

/** `VideoResponse` do contrato (seção 3.2); as datas saem em ISO-8601 UTC. */
data class VideoResponse(
	val id: UUID,
	val originalFilename: String,
	val sizeBytes: Long,
	val status: String,
	val frameCount: Int?,
	val errorMessage: String?,
	val createdAt: Instant,
	val updatedAt: Instant,
) {
	companion object {
		fun of(video: Video) = VideoResponse(
			id = video.id,
			originalFilename = video.originalFilename,
			sizeBytes = video.sizeBytes,
			status = video.status.name,
			frameCount = video.frameCount,
			errorMessage = video.errorMessage,
			createdAt = video.createdAt,
			updatedAt = video.updatedAt,
		)
	}
}

/** Resposta da listagem: `{items, page, size, total}`. */
data class VideoPageResponse(val items: List<VideoResponse>, val page: Int, val size: Int, val total: Long) {
	companion object {
		fun of(page: VideoPage) = VideoPageResponse(page.items.map(VideoResponse::of), page.page, page.size, page.total)
	}
}
