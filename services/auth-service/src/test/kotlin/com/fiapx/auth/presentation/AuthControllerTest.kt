package com.fiapx.auth.presentation

import com.fiapx.auth.support.IntegrationTest
import com.fiapx.auth.support.TestData
import org.junit.jupiter.api.Test
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AuthControllerTest : IntegrationTest() {

	@Test
	fun `a valid registration answers 201 with id, name and e-mail and no password field`() {
		val email = TestData.uniqueEmail()

		val response = register("Ana Souza", email, TestData.randomPassword())

		assertEquals(201, response.statusCode())
		val body = bodyOf(response)
		assertEquals(setOf("id", "name", "email"), body.propertyNames().toSet())
		UUID.fromString(body["id"].stringValue())
		assertEquals("Ana Souza", body["name"].stringValue())
		assertEquals(email, body["email"].stringValue())
		assertFalse(response.body().contains("password", ignoreCase = true))
	}

	@Test
	fun `an invalid e-mail answers 400 VALIDATION_ERROR`() {
		val response = register("Ana", "nao-e-um-email", TestData.randomPassword())

		assertError(response, 400, "VALIDATION_ERROR")
	}

	@Test
	fun `a password shorter than 8 characters answers 400 VALIDATION_ERROR`() {
		val response = register("Ana", TestData.uniqueEmail(), TestData.randomPassword(7))

		assertError(response, 400, "VALIDATION_ERROR")
	}

	@Test
	fun `a repeated e-mail answers 409 EMAIL_ALREADY_REGISTERED, whatever the letter case`() {
		val email = TestData.uniqueEmail()
		assertEquals(201, register("Ana", email, TestData.randomPassword()).statusCode())

		val response = register("Outra Ana", email.uppercase(), TestData.randomPassword())

		assertError(response, 409, "EMAIL_ALREADY_REGISTERED")
	}

	@Test
	fun `malformed JSON answers 400 VALIDATION_ERROR without echoing the input`() {
		val response = postRaw("/auth/register", """{"name": "Ana", "email": """)

		assertError(response, 400, "VALIDATION_ERROR")
		assertFalse(response.body().contains("Ana"))
	}

	@Test
	fun `a missing field answers 400 VALIDATION_ERROR`() {
		val response = postJson("/auth/register", mapOf("name" to "Ana", "email" to TestData.uniqueEmail()))

		assertError(response, 400, "VALIDATION_ERROR")
	}

	@Test
	fun `a body that is not JSON answers 415 in the same error format`() {
		val response = postText("/auth/register", "name=Ana")

		assertError(response, 415, "UNSUPPORTED_MEDIA_TYPE")
	}

	@Test
	fun `login answers 200 with a bearer token valid for 3600 seconds`() {
		val email = TestData.uniqueEmail()
		val password = TestData.randomPassword()
		register("Ana", email, password)

		val response = login(email, password)

		assertEquals(200, response.statusCode())
		val body = bodyOf(response)
		assertEquals(setOf("accessToken", "tokenType", "expiresIn"), body.propertyNames().toSet())
		assertEquals("Bearer", body["tokenType"].stringValue())
		assertEquals(3600, body["expiresIn"].asLong())
		assertEquals(3, body["accessToken"].stringValue().split('.').size, "JWT compacto: cabeçalho, corpo e assinatura")
	}

	@Test
	fun `wrong password and unknown e-mail get the very same 401 INVALID_CREDENTIALS response`() {
		val email = TestData.uniqueEmail()
		register("Ana", email, TestData.randomPassword())

		val wrongPassword = login(email, TestData.randomPassword())
		val unknownEmail = login(TestData.uniqueEmail(), TestData.randomPassword())

		assertError(wrongPassword, 401, "INVALID_CREDENTIALS")
		assertEquals(wrongPassword.statusCode(), unknownEmail.statusCode())
		assertEquals(wrongPassword.body(), unknownEmail.body())
		assertEquals(headersWithoutDate(wrongPassword), headersWithoutDate(unknownEmail))
	}

	@Test
	fun `concurrent registrations of the same e-mail end in one 201 and 409 for the others, never 500`() {
		val email = TestData.uniqueEmail()
		val attempts = 8
		val start = CountDownLatch(1)
		val executor = Executors.newFixedThreadPool(attempts)
		try {
			val futures = (1..attempts).map {
				executor.submit<Int> {
					start.await()
					register("Ana $it", email, TestData.randomPassword()).statusCode()
				}
			}
			start.countDown()
			val statuses = futures.map { it.get(30, TimeUnit.SECONDS) }

			assertEquals(1, statuses.count { it == 201 }, "statuses: $statuses")
			assertEquals(attempts - 1, statuses.count { it == 409 }, "statuses: $statuses")
		} finally {
			executor.shutdownNow()
		}
	}

	@Test
	fun `routes other than the public ones are denied with 403 FORBIDDEN and the error body`() {
		for (path in listOf("/auth/users", "/actuator/env", "/")) {
			assertError(get(path), 403, "FORBIDDEN")
		}
	}

	@Test
	fun `a wrong method on a public path is also 403 FORBIDDEN with the error body`() {
		assertError(get("/auth/login"), 403, "FORBIDDEN")
		assertError(postJson("/.well-known/jwks.json", mapOf("x" to 1)), 403, "FORBIDDEN")
	}

	private fun assertError(response: HttpResponse<String>, status: Int, code: String) {
		assertEquals(status, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals(setOf("code", "message"), body.propertyNames().toSet())
		assertEquals(code, body["code"].stringValue())
		assertTrue(body["message"].stringValue().isNotBlank())
	}

	private fun headersWithoutDate(response: HttpResponse<String>): Map<String, List<String>> =
		response.headers().map().filterKeys { !it.equals("date", ignoreCase = true) }
}
