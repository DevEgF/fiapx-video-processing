package com.fiapx.video.presentation

import com.fiapx.video.application.DownloadVideoUseCase
import com.fiapx.video.application.GetVideoUseCase
import com.fiapx.video.application.ListVideosUseCase
import com.fiapx.video.application.UploadVideoUseCase
import com.fiapx.video.domain.AuthenticatedUser
import com.fiapx.video.domain.VideoStatus
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RequestPart
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import java.io.IOException
import java.util.UUID

/** Envio, listagem, consulta e download de vídeos do usuário autenticado. As regras ficam nos casos de uso. */
@RestController
@RequestMapping("/videos")
class VideoController(
	private val uploadVideoUseCase: UploadVideoUseCase,
	private val listVideosUseCase: ListVideosUseCase,
	private val getVideoUseCase: GetVideoUseCase,
	private val downloadVideoUseCase: DownloadVideoUseCase,
) {

	@PostMapping(consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
	@ResponseStatus(HttpStatus.ACCEPTED)
	fun upload(@AuthenticationPrincipal jwt: Jwt, @RequestPart("file") file: MultipartFile): VideoResponse {
		val video = file.inputStream.use { content ->
			uploadVideoUseCase.upload(userOf(jwt), file.originalFilename.orEmpty(), file.size, content)
		}
		return VideoResponse.of(video)
	}

	@GetMapping
	fun list(
		@AuthenticationPrincipal jwt: Jwt,
		@RequestParam(required = false) status: VideoStatus?,
		@RequestParam(defaultValue = "0") page: Int,
		@RequestParam(defaultValue = "${ListVideosUseCase.DEFAULT_SIZE}") size: Int,
	): VideoPageResponse = VideoPageResponse.of(listVideosUseCase.list(userOf(jwt).id, status, page, size))

	@GetMapping("/{id}")
	fun get(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID): VideoResponse =
		VideoResponse.of(getVideoUseCase.get(userOf(jwt).id, id))

	/**
	 * O zip do vídeo concluído, transmitido em fluxo do armazenamento para a resposta (8 KB de cada vez, nunca o arquivo
	 * inteiro na memória). Os erros (404, 409, 503) saem antes de qualquer byte do corpo, como `{code, message}`. O fluxo do
	 * armazenamento é fechado em qualquer desfecho, inclusive quando o cliente desiste no meio.
	 */
	@GetMapping("/{id}/download")
	fun download(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID, response: HttpServletResponse) {
		downloadVideoUseCase.open(userOf(jwt).id, id).use { download ->
			response.status = HttpStatus.OK.value()
			response.contentType = ZIP
			response.setContentLengthLong(download.content.sizeBytes)
			response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDispositions.attachment(download.filename))
			try {
				download.content.stream.transferTo(response.outputStream)
			} catch (interrupted: IOException) {
				// Cliente que desistiu (ou conexão com o armazenamento que caiu): não há mais resposta a corrigir.
				log.info("download.interrupted videoId={} reason={}", id, interrupted.message)
			}
		}
	}

	/** O decodificador já garantiu `sub` UUID e `email` (ver `JwtClaimsValidator`). */
	private fun userOf(jwt: Jwt) = AuthenticatedUser(UUID.fromString(jwt.subject), checkNotNull(jwt.getClaimAsString("email")))

	private companion object {
		const val ZIP = "application/zip"
		val log = LoggerFactory.getLogger(VideoController::class.java)
	}
}
