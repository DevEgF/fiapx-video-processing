package com.fiapx.auth.presentation

import ch.qos.logback.classic.Level
import com.fiapx.auth.support.LogCapture
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.converter.HttpMessageNotWritableException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import org.springframework.web.servlet.resource.NoResourceFoundException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class RestExceptionHandlerTest {

	private val handler = RestExceptionHandler()
	private val handlerLogger = RestExceptionHandler::class.java.name

	@Test
	fun `an unexpected error answers 500 INTERNAL_ERROR without detail and logs method, path and stack trace`() {
		val failure = IllegalStateException("SELECT * FROM users WHERE email = 'ana@x.com'")
		val request = MockHttpServletRequest("POST", "/auth/login")

		val (response, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleUnexpected(failure, request) to logs.events
		}

		assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.statusCode)
		assertEquals(ErrorResponse("INTERNAL_ERROR", "Erro interno. Tente novamente mais tarde."), response.body)
		val event = events.single()
		assertEquals(Level.ERROR, event.level)
		assertContains(event.formattedMessage, "method=POST")
		assertContains(event.formattedMessage, "path=/auth/login")
		val logged = assertNotNull(event.throwableProxy, "a pilha vai para o log do servidor")
		assertEquals(IllegalStateException::class.java.name, logged.className)
	}

	@Test
	fun `a 5xx raised by Spring MVC answers INTERNAL_ERROR and is logged with its stack trace`() {
		val failure = HttpMessageNotWritableException("falha ao serializar")

		val (response, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleException(failure, webRequest("GET", "/.well-known/jwks.json")) to logs.events
		}

		assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response!!.statusCode)
		assertEquals(ErrorResponse("INTERNAL_ERROR", "Erro interno. Tente novamente mais tarde."), response.body)
		val event = events.single()
		assertEquals(Level.ERROR, event.level)
		assertContains(event.formattedMessage, "path=/.well-known/jwks.json")
		assertEquals(HttpMessageNotWritableException::class.java.name, event.throwableProxy.className)
		assertFalse(event.formattedMessage.contains("falha ao serializar"), "detalhe só na pilha, não na linha")
	}

	@Test
	fun `a wrong method answers 405 METHOD_NOT_ALLOWED in Portuguese`() {
		val response = LogCapture.capturing(ResponseEntityExceptionHandler.PAGE_NOT_FOUND_LOG_CATEGORY) {
			handler.handleException(HttpRequestMethodNotSupportedException("DELETE"), webRequest("DELETE", "/auth/login"))
		}

		assertEquals(HttpStatus.METHOD_NOT_ALLOWED, response!!.statusCode)
		assertEquals(ErrorResponse("METHOD_NOT_ALLOWED", "Método não permitido para esta rota."), response.body)
	}

	@Test
	fun `an unknown route answers 404 NOT_FOUND in Portuguese`() {
		val response = LogCapture.capturing(ResponseEntityExceptionHandler.PAGE_NOT_FOUND_LOG_CATEGORY) {
			handler.handleException(NoResourceFoundException(HttpMethod.GET, "/nada", "nada"), webRequest("GET", "/nada"))
		}

		assertEquals(HttpStatus.NOT_FOUND, response!!.statusCode)
		assertEquals(ErrorResponse("NOT_FOUND", "Recurso não encontrado."), response.body)
	}

	@Test
	fun `a non-standard status code gets a fallback code instead of failing inside the handler`() {
		assertEquals("REQUEST_ERROR", handler.errorFor(HttpStatusCode.valueOf(499)).code)
		assertEquals("INTERNAL_ERROR", handler.errorFor(HttpStatusCode.valueOf(599)).code)
		assertEquals("VALIDATION_ERROR", handler.errorFor(HttpStatusCode.valueOf(400)).code)
	}

	private fun webRequest(method: String, path: String) = ServletWebRequest(MockHttpServletRequest(method, path))
}
