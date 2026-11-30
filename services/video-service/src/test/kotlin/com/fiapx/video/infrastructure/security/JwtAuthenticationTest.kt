package com.fiapx.video.infrastructure.security

import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestJwt
import org.junit.jupiter.api.Test
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A validação do JWT é a de verdade: assinatura RS256 conferida com a chave do JWKS (servido por HTTP, como o
 * do auth-service), validade e emissor. Cada token inválido dá 401 com o corpo `{code, message}`.
 */
class JwtAuthenticationTest : IntegrationTest() {

	private fun assertUnauthorized(response: HttpResponse<String>) {
		assertEquals(401, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals(setOf("code", "message"), body.propertyNames().toSet())
		assertEquals("UNAUTHORIZED", body["code"].stringValue())
		assertTrue(body["message"].stringValue().isNotBlank())
	}

	@Test
	fun `a valid token is accepted`() {
		assertEquals(200, get("/videos", TestJwt.token()).statusCode())
	}

	@Test
	fun `no token is 401 with the error body`() {
		assertUnauthorized(get("/videos"))
	}

	@Test
	fun `an expired token is 401`() {
		assertUnauthorized(get("/videos", TestJwt.expiredToken()))
		assertUnauthorized(get("/videos", TestJwt.token(expiresAt = Instant.now().minus(Duration.ofMinutes(5)))))
	}

	@Test
	fun `a token without exp is 401, because the timestamp validator alone would let it live forever`() {
		assertUnauthorized(get("/videos", TestJwt.token(expiresAt = null)))
	}

	@Test
	fun `a token from another issuer is 401`() {
		assertUnauthorized(get("/videos", TestJwt.token(issuer = "outro-emissor")))
	}

	@Test
	fun `a token signed by another key is 401, with its own kid or pretending to have the trusted kid`() {
		assertUnauthorized(get("/videos", TestJwt.token(signedWithOtherKey = true)))
		assertUnauthorized(get("/videos", TestJwt.token(signedWithOtherKey = true, sameKidAsTrustedKey = true)))
	}

	@Test
	fun `a token with a subject that is not a UUID, or without subject, or without email, is 401`() {
		assertUnauthorized(get("/videos", TestJwt.token(subject = "ana")))
		assertUnauthorized(get("/videos", TestJwt.token(subject = null)))
		assertUnauthorized(get("/videos", TestJwt.token(email = null)))
		assertUnauthorized(get("/videos", TestJwt.token(email = "  ")))
	}

	@Test
	fun `a malformed bearer token is 401`() {
		assertUnauthorized(get("/videos", "isto.nao.e.jwt"))
		assertUnauthorized(get("/videos", "abc"))
	}

	@Test
	fun `the token is required on every video route`() {
		assertUnauthorized(get("/videos/${UUID.randomUUID()}"))
		assertUnauthorized(upload(null, "aula.mp4", byteArrayOf(1)))
		assertUnauthorized(delete("/videos"))
	}

	@Test
	fun `only the health probes are open, and with a token the unknown routes are 403 FORBIDDEN`() {
		assertEquals(200, get("/actuator/health").statusCode())
		assertEquals(200, get("/actuator/health/liveness").statusCode())
		assertEquals(200, get("/actuator/health/readiness").statusCode())
		assertUnauthorized(get("/outra-rota"))
		val denied = get("/outra-rota", TestJwt.token())
		assertEquals(403, denied.statusCode())
		assertEquals("FORBIDDEN", bodyOf(denied)["code"].stringValue())
	}
}
