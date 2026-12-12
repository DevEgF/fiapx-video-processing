package com.fiapx.auth.presentation

import com.fiapx.auth.domain.EmailAlreadyRegisteredException
import com.fiapx.auth.domain.InvalidCredentialsException
import com.fiapx.auth.domain.InvalidRegistrationException
import jakarta.servlet.http.HttpServletRequest
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * Traduz toda falha em `{code, message}`. As exceções do domínio levam a própria mensagem; as do
 * Spring MVC (JSON malformado, campo ausente, rota ou método errado, tipo de conteúdo) passam por
 * [handleExceptionInternal]; qualquer outra vira 500 sem detalhe na resposta.
 *
 * Regra de log dos 5xx: método, caminho e a exceção com a pilha, para o erro ser diagnosticável.
 * Nunca o corpo da requisição nem a query string, que podem levar senha ou outro dado do usuário.
 */
@RestControllerAdvice
class RestExceptionHandler : ResponseEntityExceptionHandler() {

	@ExceptionHandler(InvalidRegistrationException::class)
	fun handleInvalidRegistration(exception: InvalidRegistrationException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_ERROR, exception.message!!)

	@ExceptionHandler(EmailAlreadyRegisteredException::class)
	fun handleEmailAlreadyRegistered(exception: EmailAlreadyRegisteredException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.CONFLICT, ErrorCodes.EMAIL_ALREADY_REGISTERED, exception.message!!)

	@ExceptionHandler(InvalidCredentialsException::class)
	fun handleInvalidCredentials(exception: InvalidCredentialsException): ResponseEntity<ErrorResponse> =
		errorResponse(HttpStatus.UNAUTHORIZED, ErrorCodes.INVALID_CREDENTIALS, exception.message!!)

	@ExceptionHandler(Exception::class)
	fun handleUnexpected(exception: Exception, request: HttpServletRequest): ResponseEntity<ErrorResponse> {
		logServerError(HttpStatus.INTERNAL_SERVER_ERROR.value(), request.method, request.requestURI, exception)
		return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
	}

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
		const val INVALID_REQUEST_MESSAGE = "Requisição inválida: envie um JSON com todos os campos obrigatórios."
		const val REJECTED_REQUEST_MESSAGE = "A requisição não pôde ser atendida."
		const val INTERNAL_ERROR_MESSAGE = "Erro interno. Tente novamente mais tarde."
		val log = LoggerFactory.getLogger(RestExceptionHandler::class.java)
	}
}
