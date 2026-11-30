package com.fiapx.video.support

import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoPage
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoUploaded
import java.util.UUID

/**
 * Repositório em memória só para os testes de unidade dos casos de uso, com a mesma regra do
 * banco: o vídeo e o evento entram juntos ou nenhum dos dois entra. A ordem e o filtro da
 * listagem repetem os do adaptador real, que tem o seu teste contra o PostgreSQL.
 */
class InMemoryVideoRepository : VideoRepository {

	val videos = mutableListOf<Video>()
	val events = mutableListOf<VideoUploaded>()
	var failure: RuntimeException? = null

	override fun addQueued(video: Video, event: VideoUploaded) {
		failure?.let { throw it }
		videos += video
		events += event
	}

	override fun findByIdAndOwner(id: UUID, ownerId: UUID): Video? = videos.firstOrNull { it.id == id && it.userId == ownerId }

	override fun findByOwner(ownerId: UUID, status: VideoStatus?, page: Int, size: Int): VideoPage {
		val matching = videos
			.filter { it.userId == ownerId && (status == null || it.status == status) }
			.sortedWith(compareByDescending<Video> { it.createdAt }.thenBy { it.id })
		return VideoPage(matching.drop(page * size).take(size), page, size, matching.size.toLong())
	}
}
