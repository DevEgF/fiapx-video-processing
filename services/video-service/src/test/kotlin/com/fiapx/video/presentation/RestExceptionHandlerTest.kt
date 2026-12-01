package com.fiapx.video.presentation

import ch.qos.logback.classic.Level
import com.fiapx.video.domain.EmptyFileException
import com.fiapx.video.domain.FileTooLargeException
import com.fiapx.video.domain.InvalidListingException
import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.UnsupportedFormatException
import com.fiapx.video.domain.VideoNotFoundException
import com.fiapx.video.domain.VideoNotReadyException
import com.fiapx.video.domain.VideoStatus
import com.fiapx.video.support.LogCapture
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.HttpStatusCode
import org.springframework.http.converter.HttpMessageNotWritableException
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.context.request.ServletWebRequest
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import org.springframework.web.servlet.resource.NoResourceFoundException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RestExceptionHandlerTest {

	private val handler = RestExceptionHandler()
	private val handlerLogger = RestExceptionHandler::class.java.name

	@Test
	fun `each domain failure maps to its status and code with the message in Portuguese`() {
		assertEquals(HttpStatus.BAD_REQUEST to "EMPTY_FILE", handler.handleEmptyFile(EmptyFileException()).let { it.statusCode to it.body!!.code })
		assertEquals(
			HttpStatus.BAD_REQUEST to "UNSUPPORTED_FORMAT",
			handler.handleUnsupportedFormat(UnsupportedFormatException(listOf("mp4"))).let { it.statusCode to it.body!!.code },
		)
		assertEquals(
			HttpStatus.CONTENT_TOO_LARGE to "FILE_TOO_LARGE",
			handler.handleFileTooLarge(FileTooLargeException(200L * 1024 * 1024)).let { it.statusCode to it.body!!.code },
		)
		assertEquals(
			HttpStatus.NOT_FOUND to "VIDEO_NOT_FOUND",
			handler.handleVideoNotFound(VideoNotFoundException()).let { it.statusCode to it.body!!.code },
		)
		assertEquals(
			HttpStatus.BAD_REQUEST to "VALIDATION_ERROR",
			handler.handleInvalidListing(InvalidListingException("A página não pode ser negativa.")).let { it.statusCode to it.body!!.code },
		)
	}

	@Test
	fun `a video that is not ready answers 409 VIDEO_NOT_READY with the current state in the message`() {
		val response = handler.handleVideoNotReady(VideoNotReadyException(VideoStatus.PROCESSING))

		assertEquals(HttpStatus.CONFLICT, response.statusCode)
		assertEquals("VIDEO_NOT_READY", response.body!!.code)
		assertContains(response.body!!.message, "PROCESSING")
	}

	@Test
	fun `a storage failure answers 503 STORAGE_UNAVAILABLE without leaking the cause`() {
		val failure = StorageUnavailableException(IllegalStateException("connect to storage:8333 refused"))

		val (response, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleStorageUnavailable(failure, MockHttpServletRequest("POST", "/videos")) to logs.events
		}

		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.statusCode)
		assertEquals("STORAGE_UNAVAILABLE", response.body!!.code)
		assertFalse(response.body!!.message.contains("8333"))
		val event = events.single()
		assertEquals(Level.ERROR, event.level)
		assertContains(event.formattedMessage, "path=/videos")
		assertNotNull(event.throwableProxy)
	}

	@Test
	fun `a request above the multipart limit answers 413 FILE_TOO_LARGE`() {
		val response = handler.handleException(
			MaxUploadSizeExceededException(1024),
			webRequest("POST", "/videos"),
		)

		assertEquals(HttpStatus.CONTENT_TOO_LARGE, response!!.statusCode)
		assertEquals("FILE_TOO_LARGE", (response.body as ErrorResponse).code)
	}

	@Test
	fun `an unexpected error answers 500 INTERNAL_ERROR without detail and logs method, path and stack trace`() {
		val failure = IllegalStateException("INSERT INTO videos ... user_email = 'ana@x.com'")
		val request = MockHttpServletRequest("POST", "/videos")

		val (response, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleUnexpected(failure, request, MockHttpServletResponse()) to logs.events
		}

		assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response!!.statusCode)
		assertEquals(ErrorResponse("INTERNAL_ERROR", "Erro interno. Tente novamente mais tarde."), response.body)
		val event = events.single()
		assertEquals(Level.ERROR, event.level)
		assertContains(event.formattedMessage, "method=POST")
		assertContains(event.formattedMessage, "path=/videos")
		assertEquals(IllegalStateException::class.java.name, assertNotNull(event.throwableProxy).className)
	}

	@Test
	fun `when the response is already committed the handler logs the failure and writes no error body`() {
		val response = MockHttpServletResponse().apply { outputStream.write(1); flushBuffer() }

		val (body, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleUnexpected(IllegalStateException("falha no meio do download"), MockHttpServletRequest("GET", "/videos/x/download"), response) to logs.events
		}

		assertEquals(null, body)
		assertEquals(Level.ERROR, events.single().level)
		assertNotNull(events.single().throwableProxy)
	}

	@Test
	fun `a 5xx raised by Spring MVC answers INTERNAL_ERROR and is logged with its stack trace`() {
		val failure = HttpMessageNotWritableException("falha ao serializar")

		val (response, events) = LogCapture.capturing(handlerLogger) { logs ->
			handler.handleException(failure, webRequest("GET", "/videos")) to logs.events
		}

		assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response!!.statusCode)
		assertEquals(ErrorResponse("INTERNAL_ERROR", "Erro interno. Tente novamente mais tarde."), response.body)
		val event = events.single()
		assertEquals(Level.ERROR, event.level)
		assertContains(event.formattedMessage, "path=/videos")
		assertEquals(HttpMessageNotWritableException::class.java.name, event.throwableProxy.className)
		assertFalse(event.formattedMessage.contains("falha ao serializar"), "detalhe só na pilha, não na linha")
	}

	@Test
	fun `a wrong method answers 405 METHOD_NOT_ALLOWED in Portuguese`() {
		val response = LogCapture.capturing(ResponseEntityExceptionHandler.PAGE_NOT_FOUND_LOG_CATEGORY) {
			handler.handleException(HttpRequestMethodNotSupportedException("DELETE"), webRequest("DELETE", "/videos"))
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
		assertTrue(handler.errorFor(HttpStatusCode.valueOf(415)).code == "UNSUPPORTED_MEDIA_TYPE")
	}

	private fun webRequest(method: String, path: String) = ServletWebRequest(MockHttpServletRequest(method, path))
}
