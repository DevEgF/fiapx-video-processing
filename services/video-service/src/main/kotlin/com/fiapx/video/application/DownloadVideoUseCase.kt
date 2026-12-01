package com.fiapx.video.application

import com.fiapx.video.domain.StoredObject
import com.fiapx.video.domain.StoredObjectNotFoundException
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoNotReadyException
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.VideoStorage
import java.util.UUID

/** O zip pronto para ser entregue: o nome sugerido e o fluxo direto do armazenamento. Quem recebe fecha. */
data class ZipDownload(val filename: String, val content: StoredObject) : AutoCloseable {
	override fun close() = content.close()

	/** Descarta o fluxo sem ler o que falta (transferência que não terminou, ou que nem começou). */
	fun abort() = content.abort()
}

/**
 * Abre o zip de frames de um vídeo `COMPLETED` do dono. Vídeo de outro usuário e vídeo inexistente dão o mesmo erro;
 * qualquer outro estado é "ainda não está pronto". O conteúdo vem do armazenamento em fluxo, nunca carregado na memória.
 */
class DownloadVideoUseCase(private val videos: VideoRepository, private val storage: VideoStorage) {

	fun open(ownerId: UUID, videoId: UUID): ZipDownload {
		val video = videos.findByIdAndOwner(videoId, ownerId) ?: throw VideoNotFoundException()
		if (video.status != VideoStatus.COMPLETED) throw VideoNotReadyException(video.status)
		val zipKey = checkNotNull(video.zipKey) { "vídeo $videoId concluído sem zipKey" }
		val filename = zipFilename(video.originalFilename)
		val content = try {
			storage.open(zipKey)
		} catch (missing: StoredObjectNotFoundException) {
			throw IllegalStateException("vídeo $videoId concluído, mas o zip $zipKey não existe no armazenamento", missing)
		}
		return ZipDownload(filename, content)
	}

	private fun zipFilename(originalFilename: String): String {
		val withoutExtension = originalFilename.substringBeforeLast('.', originalFilename)
		val safe = withoutExtension.codePoints()
			.filter { it !in FORBIDDEN_CODE_POINTS && Character.getType(it) !in REMOVED_TYPES }
			.collect(::StringBuilder, StringBuilder::appendCodePoint, StringBuilder::append)
			.toString()
			.trim()
		return "${safe.ifEmpty { FALLBACK_BASE }}_frames.zip"
	}

	private companion object {
		const val FALLBACK_BASE = "video"
		val FORBIDDEN_CODE_POINTS = setOf('"'.code, '/'.code, '\\'.code)

		/** Controle, formatação (como U+202E), separadores de linha e de parágrafo. */
		val REMOVED_TYPES = setOf(
			Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
		)
	}
}
