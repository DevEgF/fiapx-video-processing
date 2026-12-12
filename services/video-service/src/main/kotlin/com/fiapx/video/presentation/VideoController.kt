package com.fiapx.video.presentation

import com.fiapx.video.application.DownloadVideoUseCase
import com.fiapx.video.application.GetVideoUseCase
import com.fiapx.video.application.ListVideosUseCase
import com.fiapx.video.application.UploadVideoUseCase
import com.fiapx.video.domain.AuthenticatedUser
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.domain.StoredObject
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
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
	 * inteiro na memória). Os erros (404, 409, 503) saem antes de qualquer byte do corpo, como `{code, message}`. `HEAD` recebe
	 * os mesmos cabeçalhos e códigos, sem corpo.
	 *
	 * A leitura do armazenamento e a escrita ao cliente são separadas: cliente que desiste é INFO e o fluxo é abortado
	 * (não se lê o resto do objeto); falha do armazenamento no meio do corpo é ERROR e a exceção sobe, para o contêiner
	 * encerrar a conexão (o `Content-Length` já foi anunciado; nenhum JSON de erro entra no meio do zip).
	 */
	@GetMapping("/{id}/download")
	fun download(@AuthenticationPrincipal jwt: Jwt, @PathVariable id: UUID, request: HttpServletRequest, response: HttpServletResponse) {
		val download = downloadVideoUseCase.open(userOf(jwt).id, id)
		var finished = false
		try {
			response.status = HttpStatus.OK.value()
			response.contentType = ZIP
			// O Content-Length é anunciado antes do corpo. Se o armazenamento falhar no meio, o contêiner mantém a conexão aberta
			// e o cliente ficaria esperando os bytes que faltam; com `Connection: close` ela é encerrada ao fim da resposta.
			response.setHeader(HttpHeaders.CONNECTION, "close")
			response.setContentLengthLong(download.content.sizeBytes)
			response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDispositions.attachment(download.filename))
			// HEAD só quer os cabeçalhos: o objeto não é lido e o fluxo é abortado.
			finished = !HttpMethod.HEAD.matches(request.method) && copy(download.content, response, id)
		} catch (failure: StorageReadException) {
			// Antes do primeiro byte enviado a resposta ainda pode ser trocada pelo erro; depois, o contêiner encerra a conexão.
			if (!response.isCommitted) response.reset()
			throw IllegalStateException("falha ao ler do armazenamento o zip do vídeo $id", failure.cause)
		} finally {
			if (finished) download.close() else download.abort()
		}
	}

	/** `true` se o objeto inteiro foi entregue; `false` se o cliente desistiu. Falha de leitura do armazenamento lança [StorageReadException]. */
	private fun copy(content: StoredObject, response: HttpServletResponse, id: UUID): Boolean {
		val buffer = ByteArray(BUFFER_SIZE)
		val output = response.outputStream
		var sent = 0L
		while (true) {
			val read = try {
				content.stream.read(buffer)
			} catch (failure: IOException) {
				throw StorageReadException(failure)
			} catch (failure: RuntimeException) {
				throw StorageReadException(failure)
			}
			if (read < 0) break
			try {
				output.write(buffer, 0, read)
			} catch (aborted: IOException) {
				log.info("download.interrupted videoId={} sentBytes={} reason={}", id, sent, aborted.message)
				return false
			}
			sent += read
		}
		return true
	}

	/** A leitura do armazenamento falhou (as escritas ao cliente nunca viram esta exceção). */
	private class StorageReadException(cause: Throwable) : RuntimeException(cause)

	/** O decodificador já garantiu `sub` UUID e `email` (ver `JwtClaimsValidator`). */
	private fun userOf(jwt: Jwt) = AuthenticatedUser(UUID.fromString(jwt.subject), checkNotNull(jwt.getClaimAsString("email")))

	private companion object {
		const val ZIP = "application/zip"
		const val BUFFER_SIZE = 8192
		val log = LoggerFactory.getLogger(VideoController::class.java)
	}
}
