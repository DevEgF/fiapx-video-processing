package com.fiapx.video.infrastructure.persistence

import com.fiapx.video.domain.ProcessingFailed
import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.TransitionResult
import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoPage
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoUploaded
import com.fiapx.video.infrastructure.messaging.OutboxEventSerializer
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

/**
 * [VideoRepository] em SQL puro (JDBC): as inserções são estritas (um id repetido falha, em vez de
 * sobrescrever) e a gravação do vídeo e a do outbox compartilham uma só transação.
 */
class JdbcVideoRepository(
	private val jdbc: JdbcClient,
	private val transactions: TransactionTemplate,
	private val serializer: OutboxEventSerializer,
) : VideoRepository {

	override fun addQueued(video: Video, event: VideoUploaded) {
		val payload = serializer.serialize(event)
		transactions.executeWithoutResult {
			jdbc.sql(
				"""
				INSERT INTO videos (id, user_id, user_email, original_filename, size_bytes, storage_key, status, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
				""",
			)
				.params(
					video.id, video.userId, video.userEmail, video.originalFilename, video.sizeBytes, video.storageKey,
					video.status.name, Timestamp.from(video.createdAt), Timestamp.from(video.updatedAt),
				)
				.update()
			jdbc.sql("INSERT INTO outbox (id, routing_key, payload, created_at) VALUES (?, ?, ?::jsonb, ?)")
				.params(event.eventId, VideoUploaded.ROUTING_KEY, payload, Timestamp.from(event.occurredAt))
				.update()
		}
	}

	override fun findByIdAndOwner(id: UUID, ownerId: UUID): Video? =
		jdbc.sql("SELECT $COLUMNS FROM videos WHERE id = ? AND user_id = ?")
			.params(id, ownerId)
			.query { rs, _ -> rs.toVideo() }
			.optional()
			.orElse(null)

	override fun findByOwner(ownerId: UUID, status: VideoStatus?, page: Int, size: Int): VideoPage {
		// O filtro de estado entra no SQL só quando existe; os valores sempre vão como parâmetros.
		val filter = if (status == null) "" else " AND status = ?"
		val filterParams = listOfNotNull<Any>(ownerId, status?.name)
		val total = jdbc.sql("SELECT count(*) FROM videos WHERE user_id = ?$filter")
			.params(filterParams)
			.query(Long::class.java)
			.single()
		val items = jdbc.sql("SELECT $COLUMNS FROM videos WHERE user_id = ?$filter ORDER BY created_at DESC, id LIMIT ? OFFSET ?")
			.params(filterParams + listOf<Any>(size, page.toLong() * size))
			.query { rs, _ -> rs.toVideo() }
			.list()
		return VideoPage(items, page, size, total)
	}

	override fun applyTransition(videoId: UUID, transition: StatusTransition, at: Instant): TransitionResult {
		// Uma só instrução, condicional ao estado de origem: o PostgreSQL trava a linha, e quem chega depois de um estado
		// final reavalia o WHERE sobre a linha já gravada e não encontra nada para mudar (READ COMMITTED).
		val (assignments, values) = when (transition) {
			StatusTransition.Started -> "" to emptyList()
			is StatusTransition.Completed -> ", zip_key = ?, frame_count = ?" to listOf<Any>(transition.zipKey, transition.frameCount)
			is StatusTransition.Failed -> ", error_message = ?" to listOf<Any>(transition.reason)
		}
		val sources = transition.allowedFrom.map { it.name }
		val updated = jdbc.sql("UPDATE videos SET status = ?, updated_at = ?$assignments WHERE id = ? AND status IN (${placeholders(sources.size)})")
			.params(listOf<Any>(transition.target.name, Timestamp.from(at)) + values + listOf<Any>(videoId) + sources)
			.update()
		return if (updated > 0) TransitionResult.APPLIED else missingOrIgnored(videoId)
	}

	override fun failWithNotification(videoId: UUID, reason: String, eventId: UUID, at: Instant): TransitionResult {
		val failed = StatusTransition.Failed(reason)
		val sources = failed.allowedFrom.map { it.name }
		return checkNotNull(
			transactions.execute {
				val owner = jdbc.sql(
					"""
					UPDATE videos SET status = ?, error_message = ?, updated_at = ?
					WHERE id = ? AND status IN (${placeholders(sources.size)})
					RETURNING user_id, user_email, original_filename
					""",
				)
					.params(listOf<Any>(failed.target.name, failed.reason, Timestamp.from(at), videoId) + sources)
					.query { rs, _ -> Triple(rs.getObject("user_id", UUID::class.java), rs.getString("user_email"), rs.getString("original_filename")) }
					.optional()
				if (owner.isEmpty) return@execute missingOrIgnored(videoId)
				val (userId, userEmail, originalFilename) = owner.get()
				val event = ProcessingFailed(eventId, at, videoId, userId, userEmail, originalFilename, failed.reason)
				jdbc.sql("INSERT INTO outbox (id, routing_key, payload, created_at) VALUES (?, ?, ?::jsonb, ?)")
					.params(event.eventId, ProcessingFailed.ROUTING_KEY, serializer.serialize(event), Timestamp.from(event.occurredAt))
					.update()
				TransitionResult.APPLIED
			},
		)
	}

	/** Nenhuma linha mudou: o vídeo existe e a transição não vale no estado dele, ou não existe. */
	private fun missingOrIgnored(videoId: UUID): TransitionResult {
		val exists = jdbc.sql("SELECT count(*) FROM videos WHERE id = ?").param(videoId).query(Long::class.java).single() > 0
		return if (exists) TransitionResult.IGNORED else TransitionResult.NOT_FOUND
	}

	private fun placeholders(count: Int) = List(count) { "?" }.joinToString(", ")

	private fun ResultSet.toVideo() = Video(
		id = getObject("id", UUID::class.java),
		userId = getObject("user_id", UUID::class.java),
		userEmail = getString("user_email"),
		originalFilename = getString("original_filename"),
		sizeBytes = getLong("size_bytes"),
		storageKey = getString("storage_key"),
		status = VideoStatus.valueOf(getString("status")),
		createdAt = getTimestamp("created_at").toInstant(),
		updatedAt = getTimestamp("updated_at").toInstant(),
		zipKey = getString("zip_key"),
		frameCount = getObject("frame_count") as Int?,
		errorMessage = getString("error_message"),
	)

	private companion object {
		const val COLUMNS =
			"id, user_id, user_email, original_filename, size_bytes, storage_key, status, zip_key, frame_count, error_message, created_at, updated_at"
	}
}
