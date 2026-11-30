package com.fiapx.auth.presentation

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.access.AccessDeniedHandler
import tools.jackson.databind.json.JsonMapper

/*
 * Respostas `{code, message}` para o que o Spring Security barra antes do Spring MVC (onde o
 * RestExceptionHandler não alcança). O corpo é escrito direto na resposta, sem `sendError`: assim não
 * há o despacho para `/error`, que também seria negado e sairia vazio.
 *
 * Para reaproveitar em outro serviço, só muda a recusa passada ao JsonAuthenticationEntryPoint:
 * SecurityRejection.UNAUTHORIZED onde o serviço autentica (token ausente ou inválido) e
 * SecurityRejection.FORBIDDEN onde ele não autentica ninguém, como aqui.
 */

/** Status e corpo de uma recusa do Spring Security. */
data class SecurityRejection(val status: HttpStatus, val body: ErrorResponse) {
	companion object {
		val UNAUTHORIZED = SecurityRejection(
			HttpStatus.UNAUTHORIZED,
			ErrorResponse(ErrorCodes.UNAUTHORIZED, "Autenticação necessária: envie um token de acesso válido."),
		)
		val FORBIDDEN = SecurityRejection(
			HttpStatus.FORBIDDEN,
			ErrorResponse(ErrorCodes.FORBIDDEN, "Acesso negado a esta rota."),
		)
	}
}

/** Requisição sem autenticação aceita: escreve a recusa escolhida na configuração de segurança. */
class JsonAuthenticationEntryPoint(
	private val jsonMapper: JsonMapper,
	private val rejection: SecurityRejection,
) : AuthenticationEntryPoint {

	override fun commence(request: HttpServletRequest, response: HttpServletResponse, authException: AuthenticationException) =
		writeRejection(jsonMapper, response, rejection)
}

/** Requisição autenticada sem permissão: sempre 403 `FORBIDDEN`. */
class JsonAccessDeniedHandler(private val jsonMapper: JsonMapper) : AccessDeniedHandler {

	override fun handle(request: HttpServletRequest, response: HttpServletResponse, accessDeniedException: AccessDeniedException) =
		writeRejection(jsonMapper, response, SecurityRejection.FORBIDDEN)
}

private fun writeRejection(jsonMapper: JsonMapper, response: HttpServletResponse, rejection: SecurityRejection) {
	response.status = rejection.status.value()
	response.contentType = MediaType.APPLICATION_JSON_VALUE
	response.characterEncoding = Charsets.UTF_8.name()
	jsonMapper.writeValue(response.outputStream, rejection.body)
}
