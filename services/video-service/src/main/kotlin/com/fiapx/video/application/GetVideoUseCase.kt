package com.fiapx.video.application

import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoRepository
import java.util.UUID

/** Consulta um vídeo do dono. Vídeo de outro usuário e vídeo inexistente dão exatamente o mesmo erro. */
class GetVideoUseCase(private val videos: VideoRepository) {

	fun get(ownerId: UUID, videoId: UUID): Video = videos.findByIdAndOwner(videoId, ownerId) ?: throw VideoNotFoundException()
}
