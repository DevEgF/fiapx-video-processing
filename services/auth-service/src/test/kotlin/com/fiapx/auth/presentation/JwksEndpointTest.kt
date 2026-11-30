package com.fiapx.auth.presentation

import com.fiapx.auth.support.IntegrationTest
import com.fiapx.auth.support.TestData
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JwksEndpointTest : IntegrationTest() {

	@Test
	fun `the JWKS has the public RSA key with kid and none of the private parameters`() {
		val response = get("/.well-known/jwks.json")

		assertEquals(200, response.statusCode())
		assertTrue(response.headers().firstValue("Content-Type").get().startsWith("application/json"))
		val keys = bodyOf(response)["keys"]
		assertEquals(1, keys.size())
		val key = keys[0]
		assertEquals(setOf("kty", "n", "e", "kid", "use", "alg"), key.propertyNames().toSet())
		assertEquals("RSA", key["kty"].stringValue())
		assertEquals("sig", key["use"].stringValue())
		assertEquals("RS256", key["alg"].stringValue())
		assertTrue(key["kid"].stringValue().isNotBlank())
		for (privateParameter in listOf("d", "p", "q", "dp", "dq", "qi", "oth")) {
			assertTrue(key[privateParameter] == null, "parâmetro privado '$privateParameter' exposto")
		}
	}

	@Test
	fun `the kid is the RFC 7638 thumbprint of the public key`() {
		val key = JWKSet.parse(get("/.well-known/jwks.json").body()).keys.single()

		assertEquals(key.computeThumbprint().toString(), key.keyID)
	}

	@Test
	fun `an issued token validates against the JWKS, as the other services will do`() {
		val email = TestData.uniqueEmail()
		val password = TestData.randomPassword()
		val userId = bodyOf(register("Ana Souza", email, password))["id"].stringValue()
		val token = bodyOf(login(email, password))["accessToken"].stringValue()
		val decoder = NimbusJwtDecoder.withJwkSetUri(uri("/.well-known/jwks.json").toString()).build().apply {
			setJwtValidator(JwtValidators.createDefaultWithIssuer("fiapx-auth"))
		}

		val jwt = decoder.decode(token)

		assertEquals(userId, jwt.subject)
		assertEquals(email, jwt.getClaimAsString("email"))
		assertEquals("Ana Souza", jwt.getClaimAsString("name"))
		val kid = JWKSet.parse(get("/.well-known/jwks.json").body()).keys.single().keyID
		assertEquals(kid, SignedJWT.parse(token).header.keyID)
	}
}
