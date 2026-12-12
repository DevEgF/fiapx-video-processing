package com.fiapx.video.support

import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoUploaded
import java.time.Instant
import java.util.UUID

/** Fábricas de dados de domínio para os testes. */
object TestVideos {

	fun video(
		ownerId: UUID = UUID.randomUUID(),
		id: UUID = UUID.randomUUID(),
		status: VideoStatus = VideoStatus.QUEUED,
		createdAt: Instant = Instant.parse("2026-11-23T14:05:12Z"),
		email: String = TestData.uniqueEmail(),
		filename: String = "aula.mp4",
	) = Video(
		id = id,
		userId = ownerId,
		userEmail = email,
		originalFilename = filename,
		sizeBytes = 1024,
		storageKey = "uploads/$id/source.mp4",
		status = status,
		createdAt = createdAt,
		updatedAt = createdAt,
	)

	fun uploaded(video: Video, eventId: UUID = UUID.randomUUID()) = VideoUploaded(
		eventId = eventId,
		occurredAt = video.createdAt,
		videoId = video.id,
		userId = video.userId,
		userEmail = video.userEmail,
		originalFilename = video.originalFilename,
		storageKey = video.storageKey,
	)
}
