package com.fiapx.video.presentation

import com.fiapx.video.application.UploadAdmission
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper

/**
 * Admissão do envio, antes de o corpo multipart ser lido (que o gravaria em `/tmp` inteiro). Só atua em
 * `POST /videos`, depois da autorização na cadeia do Spring Security: requisição sem autenticação válida é 401 e
 * não reserva nada. Decide pelo `Content-Length` declarado:
 * - ausente (transferência em pedaços): 411 `LENGTH_REQUIRED`;
 * - acima de [maxRequestBytes]: 413 `FILE_TOO_LARGE`, sem ler o corpo;
 * - não cabe no orçamento de envios em andamento: 503 `UPLOAD_CAPACITY_EXCEEDED` com `Retry-After: 5`;
 * - senão reserva os bytes, segue a cadeia e devolve a reserva no `finally`, qualquer que seja o resultado.
 */
class UploadAdmissionFilter(
	private val admission: UploadAdmission,
	private val maxRequestBytes: Long,
	private val jsonMapper: JsonMapper,
) : OncePerRequestFilter() {

	override fun shouldNotFilter(request: HttpServletRequest): Boolean =
		request.method != "POST" || request.requestURI.trimEnd('/') != "/videos"

	override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
		val length = request.contentLengthLong
		when {
			length < 0 -> reject(response, HttpStatus.LENGTH_REQUIRED, ErrorCodes.LENGTH_REQUIRED, "Informe o tamanho do envio (Content-Length).")
			length > maxRequestBytes -> reject(response, HttpStatus.CONTENT_TOO_LARGE, ErrorCodes.FILE_TOO_LARGE, "O arquivo excede o tamanho máximo permitido.")
			!admission.tryReserve(length) -> {
				response.setHeader("Retry-After", RETRY_AFTER_SECONDS)
				reject(response, HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.UPLOAD_CAPACITY_EXCEEDED, "Muitos envios em andamento. Tente novamente em instantes.")
			}
			else -> try {
				chain.doFilter(request, response)
			} finally {
				admission.release(length)
			}
		}
	}

	private fun reject(response: HttpServletResponse, status: HttpStatus, code: String, message: String) {
		response.status = status.value()
		response.contentType = MediaType.APPLICATION_JSON_VALUE
		response.characterEncoding = Charsets.UTF_8.name()
		jsonMapper.writeValue(response.outputStream, ErrorResponse(code, message))
	}

	private companion object {
		const val RETRY_AFTER_SECONDS = "5"
	}
}
