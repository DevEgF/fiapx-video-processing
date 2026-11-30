package com.fiapx.auth.presentation

import com.fiapx.auth.domain.EmailAlreadyRegisteredException
import com.fiapx.auth.domain.InvalidCredentialsException
import com.fiapx.auth.domain.InvalidRegistrationException
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler

/**
 * Traduz toda falha em `{code, message}`. As exceções do domínio levam a própria mensagem; as do
 * Spring MVC (JSON malformado, campo ausente, método ou tipo de conteúdo errado) passam por
 * [handleExceptionInternal]; qualquer outra vira 500 sem detalhe interno.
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
	fun handleUnexpected(exception: Exception): ResponseEntity<ErrorResponse> {
		// Só a classe: a mensagem e a pilha podem carregar SQL, e-mail ou outro dado do usuário.
		log.error("request.failed exceptionClass={}", exception.javaClass.name)
		return errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
	}

	override fun handleExceptionInternal(
		ex: Exception,
		body: Any?,
		headers: HttpHeaders,
		statusCode: HttpStatusCode,
		request: WebRequest,
	): ResponseEntity<Any>? {
		val error = when {
			statusCode.value() == HttpStatus.BAD_REQUEST.value() -> ErrorResponse(ErrorCodes.VALIDATION_ERROR, INVALID_REQUEST_MESSAGE)
			statusCode.is5xxServerError -> ErrorResponse(ErrorCodes.INTERNAL_ERROR, INTERNAL_ERROR_MESSAGE)
			// 404, 405, 406, 415...: o nome do status como código (METHOD_NOT_ALLOWED etc.).
			else -> ErrorResponse(HttpStatus.valueOf(statusCode.value()).name, REJECTED_REQUEST_MESSAGE)
		}
		return ResponseEntity(error, headers, statusCode)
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
