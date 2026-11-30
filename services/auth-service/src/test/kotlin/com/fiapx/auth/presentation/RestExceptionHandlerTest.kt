package com.fiapx.auth.presentation

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class RestExceptionHandlerTest {

	private val handler = RestExceptionHandler()

	@Test
	fun `an unexpected error answers 500 INTERNAL_ERROR without internal detail, in the response or in the log`() {
		val logger = LoggerFactory.getLogger(RestExceptionHandler::class.java) as Logger
		val appender = ListAppender<ILoggingEvent>().apply { start() }
		logger.addAppender(appender)
		try {
			val response = handler.handleUnexpected(IllegalStateException("SELECT * FROM users WHERE email = 'ana@x.com'"))

			assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.statusCode)
			assertEquals("INTERNAL_ERROR", response.body!!.code)
			assertFalse(response.body!!.message.contains("users"))
			val event = appender.list.single()
			assertEquals("request.failed exceptionClass=java.lang.IllegalStateException", event.formattedMessage)
			assertNull(event.throwableProxy, "a mensagem da exceção pode carregar dados do usuário")
		} finally {
			logger.detachAppender(appender)
		}
	}
}
