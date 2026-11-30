package com.fiapx.video.presentation

import com.fiapx.video.application.GetVideoUseCase
import com.fiapx.video.application.ListVideosUseCase
import com.fiapx.video.application.UploadVideoUseCase
import com.fiapx.video.domain.AuthenticatedUser
import com.fiapx.video.domain.VideoStatus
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
import java.util.UUID

/** Envio, listagem e consulta de vídeos do usuário autenticado. As regras ficam nos casos de uso. */
@RestController
@RequestMapping("/videos")
class VideoController(
	private val uploadVideoUseCase: UploadVideoUseCase,
	private val listVideosUseCase: ListVideosUseCase,
	private val getVideoUseCase: GetVideoUseCase,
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

	/** O decodificador já garantiu `sub` UUID e `email` (ver `JwtClaimsValidator`). */
	private fun userOf(jwt: Jwt) = AuthenticatedUser(UUID.fromString(jwt.subject), checkNotNull(jwt.getClaimAsString("email")))
}
