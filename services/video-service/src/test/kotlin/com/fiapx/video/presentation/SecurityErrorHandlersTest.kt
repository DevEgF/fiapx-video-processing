package com.fiapx.video.presentation

import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.authentication.InsufficientAuthenticationException
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Os dois tratadores que os outros serviços reaproveitam, inclusive a variante 401 que este não usa. */
class SecurityErrorHandlersTest {

	private val jsonMapper = JsonMapper.builder().build()

	@Test
	fun `the entry point writes the rejection it was configured with, as JSON`() {
		val response = MockHttpServletResponse()

		JsonAuthenticationEntryPoint(jsonMapper, SecurityRejection.UNAUTHORIZED)
			.commence(MockHttpServletRequest("GET", "/videos"), response, InsufficientAuthenticationException("sem token"))

		assertEquals(401, response.status)
		assertJsonError(response, "UNAUTHORIZED")
	}

	@Test
	fun `access denied is always 403 FORBIDDEN, as JSON`() {
		val response = MockHttpServletResponse()

		JsonAccessDeniedHandler(jsonMapper).handle(MockHttpServletRequest("GET", "/videos"), response, AccessDeniedException("negado"))

		assertEquals(403, response.status)
		assertJsonError(response, "FORBIDDEN")
	}

	private fun assertJsonError(response: MockHttpServletResponse, code: String) {
		assertTrue(response.contentType!!.startsWith("application/json"))
		val body = jsonMapper.readTree(response.contentAsString)
		assertEquals(setOf("code", "message"), body.propertyNames().toSet())
		assertEquals(code, body["code"].stringValue())
		assertTrue(body["message"].stringValue().isNotBlank())
	}
}
