package com.fiapx.video.presentation

import com.fiapx.video.domain.EmptyFileException
import com.fiapx.video.domain.FileTooLargeException
import com.fiapx.video.domain.InvalidListingException
import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.UnsupportedFormatException
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoNotReadyException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.context.request.WebRequest
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * Traduz toda falha em `{code, message}`. As exceções do domínio levam a própria mensagem; as do
 * Spring MVC (campo ausente, parâmetro inválido, rota ou método errado, tipo de conteúdo) passam por
 * [handleExceptionInternal]; qualquer outra vira 500 sem detalhe na resposta.
 *
 * Regra de log dos 5xx: método, caminho e a exceção com a pilha, para o erro ser diagnosticável.
 * Nunca o corpo da requisição nem a query string.
 */
@RestControllerAdvice
class RestExceptionHandler : ResponseEntityExceptionHandler() {

	@ExceptionHandler(EmptyFileException::class)
	fun handleEmptyFile(exception: EmptyFileException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.BAD_REQUEST, ErrorCodes.EMPTY_FILE, exception.message!!)

	@ExceptionHandler(UnsupportedFormatException::class)
	fun handleUnsupportedFormat(exception: UnsupportedFormatException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.BAD_REQUEST, ErrorCodes.UNSUPPORTED_FORMAT, exception.message!!)

	@ExceptionHandler(FileTooLargeException::class)
	fun handleFileTooLarge(exception: FileTooLargeException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.CONTENT_TOO_LARGE, ErrorCodes.FILE_TOO_LARGE, exception.message!!)

	@ExceptionHandler(InvalidListingException::class)
	fun handleInvalidListing(exception: InvalidListingException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_ERROR, exception.message!!)

	@ExceptionHandler(VideoNotFoundException::class)
	fun handleVideoNotFound(exception: VideoNotFoundException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.NOT_FOUND, ErrorCodes.VIDEO_NOT_FOUND, exception.message!!)

	@ExceptionHandler(VideoNotReadyException::class)
	fun handleVideoNotReady(exception: VideoNotReadyException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.CONFLICT, ErrorCodes.VIDEO_NOT_READY, exception.message!!)

	@ExceptionHandler(StorageUnavailableException::class)
	fun handleStorageUnavailable(exception: StorageUnavailableException, request: HttpServletRequest): ResponseEntity<ErrorResponse> {
		logServerError(HttpStatus.SERVICE_UNAVAILABLE.value(), request.method, request.requestURI, exception)
		return errorResponse(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.STORAGE_UNAVAILABLE, exception.message!!)
	}

	@ExceptionHandler(Exception::class)
	fun handleUnexpected(exception: Exception, request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<ErrorResponse>? {
		logServerError(HttpStatus.INTERNAL_SERVER_ERROR.value(), request.method, request.requestURI, exception)
		// Resposta já enviada (um download que falhou no meio): escrever o JSON de erro o misturaria ao corpo. Sem corpo,
		// o contêiner encerra a conexão e o cliente vê a transferência incompleta.
		if (response.isCommitted) return null
		return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
	}

	/** O limite do multipart do Spring (`app.upload.max-size`) é o mesmo 413 `FILE_TOO_LARGE` do caso de uso. */
	override fun handleMaxUploadSizeExceededException(
		ex: MaxUploadSizeExceededException,
		headers: HttpHeaders,
		status: HttpStatusCode,
		request: WebRequest,
	): ResponseEntity<Any>? = ResponseEntity(
		ErrorResponse(ErrorCodes.FILE_TOO_LARGE, "O arquivo excede o tamanho máximo permitido."),
		headers,
		HttpStatus.CONTENT_TOO_LARGE,
	)

	override fun handleExceptionInternal(
		ex: Exception,
		body: Any?,
		headers: HttpHeaders,
		statusCode: HttpStatusCode,
		request: WebRequest,
	): ResponseEntity<Any>? {
		if (statusCode.is5xxServerError) {
			val servletRequest = (request as? ServletWebRequest)?.request
			logServerError(statusCode.value(), servletRequest?.method, servletRequest?.requestURI, ex)
		}
		return ResponseEntity(errorFor(statusCode), headers, statusCode)
	}

	/** Código e mensagem de um status vindo do Spring MVC; nunca lança, mesmo para status fora do padrão. */
	internal fun errorFor(statusCode: HttpStatusCode): ErrorResponse = when {
		statusCode.value() == HttpStatus.BAD_REQUEST.value() -> ErrorResponse(ErrorCodes.VALIDATION_ERROR, INVALID_REQUEST_MESSAGE)
		statusCode.value() == HttpStatus.NOT_FOUND.value() -> ErrorResponse(ErrorCodes.NOT_FOUND, "Recurso não encontrado.")
		statusCode.value() == HttpStatus.METHOD_NOT_ALLOWED.value() ->
			ErrorResponse(ErrorCodes.METHOD_NOT_ALLOWED, "Método não permitido para esta rota.")
		statusCode.is5xxServerError -> ErrorResponse(ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
		// 406, 415...: o nome do status como código (UNSUPPORTED_MEDIA_TYPE etc.).
		else -> ErrorResponse(HttpStatus.resolve(statusCode.value())?.name ?: ErrorCodes.REQUEST_ERROR, REJECTED_REQUEST_MESSAGE)
	}

	private fun logServerError(status: Int, method: String?, path: String?, exception: Exception) {
		log.error("request.failed status={} method={} path={}", status, method, path, exception)
	}

	private fun errorResponse(status: HttpStatus, code: String, message: String): ResponseEntity<ErrorResponse> =
		ResponseEntity.status(status).body(ErrorResponse(code, message))

	private companion object {
		const val INVALID_REQUEST_MESSAGE = "Requisição inválida: confira os parâmetros e o campo file do envio."
		const val REJECTED_REQUEST_MESSAGE = "A requisição não pôde ser atendida."
		const val INTERNAL_ERROR_MESSAGE = "Erro interno. Tente novamente mais tarde."
		val log = LoggerFactory.getLogger(RestExceptionHandler::class.java)
	}
}
