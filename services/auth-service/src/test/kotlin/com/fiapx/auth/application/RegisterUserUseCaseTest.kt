package com.fiapx.auth.application

import com.fiapx.auth.domain.EmailAlreadyRegisteredException
import com.fiapx.auth.domain.InvalidRegistrationException
import com.fiapx.auth.infrastructure.security.BCryptPasswordHasher
import com.fiapx.auth.support.InMemoryUserRepository
import com.fiapx.auth.support.TestData
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.stream.Stream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class RegisterUserUseCaseTest {

	private val now = Instant.parse("2026-11-29T12:00:00Z")
	private val users = InMemoryUserRepository()
	private val useCase = RegisterUserUseCase(users, BCryptPasswordHasher(strength = 4), Clock.fixed(now, ZoneOffset.UTC))

	@Test
	fun `stores the password as a BCrypt hash, never as the plain text`() {
		val password = TestData.randomPassword()

		val user = useCase.register("Ana", "ana@x.com", password)

		val stored = users.findByEmail("ana@x.com")!!
		assertEquals(user, stored)
		assertNotEquals(password, stored.passwordHash)
		assertTrue(stored.passwordHash.startsWith("\$2"), "hash no formato BCrypt")
		assertTrue(BCryptPasswordEncoder().matches(password, stored.passwordHash))
	}

	@Test
	fun `refuses an e-mail already registered with another letter case`() {
		useCase.register("Ana", "Ana@x.com", TestData.randomPassword())

		assertFailsWith<EmailAlreadyRegisteredException> {
			useCase.register("Outra Ana", "ana@x.com", TestData.randomPassword())
		}
		assertEquals(1, users.all().size)
	}

	@Test
	fun `stores the e-mail in lower case without surrounding spaces and the name trimmed`() {
		val user = useCase.register("  Ana Souza ", "  Ana.Souza@X.COM ", TestData.randomPassword())

		assertEquals("ana.souza@x.com", user.email)
		assertEquals("Ana Souza", user.name)
		assertEquals(user, users.findByEmail("ana.souza@x.com"))
	}

	@Test
	fun `assigns a new id and the creation instant from the clock`() {
		val first = useCase.register("Ana", TestData.uniqueEmail(), TestData.randomPassword())
		val second = useCase.register("Bia", TestData.uniqueEmail(), TestData.randomPassword())

		assertNotEquals(first.id, second.id)
		assertEquals(now, first.createdAt)
	}

	@Test
	fun `accepts the boundary values of every field`() {
		val email = "${"a".repeat(248)}@x.com"

		val user = useCase.register("N".repeat(120), email, TestData.randomPassword(72))

		assertEquals(254, user.email.length)
		assertEquals(1, useCase.register("N", TestData.uniqueEmail(), TestData.randomPassword(8)).name.length)
	}

	@Test
	fun `characters outside the BMP count as one character each, within the 72-byte limit`() {
		// Cada um ocupa 2 unidades UTF-16 e 4 bytes: 120 cabem no nome, 8 na senha (32 bytes) e 18 também (72 bytes).
		val user = useCase.register(nonBmp.repeat(120), TestData.uniqueEmail(), nonBmp.repeat(8))

		assertEquals(120, user.name.codePointCount(0, user.name.length))
		useCase.register("Ana", TestData.uniqueEmail(), nonBmp.repeat(18))
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidInputs")
	fun `refuses invalid input before storing anything`(case: String, name: String, email: String, password: String) {
		val error = assertFailsWith<InvalidRegistrationException> { useCase.register(name, email, password) }

		assertTrue(error.message!!.isNotBlank())
		assertTrue(users.all().isEmpty(), case)
	}

	companion object {
		@JvmStatic
		fun invalidInputs(): Stream<Arguments> = Stream.of(
			Arguments.of("nome em branco", "   ", TestData.uniqueEmail(), TestData.randomPassword()),
			Arguments.of("nome com 121 caracteres", "N".repeat(121), TestData.uniqueEmail(), TestData.randomPassword()),
			Arguments.of("e-mail sem arroba", "Ana", "ana.x.com", TestData.randomPassword()),
			Arguments.of("e-mail sem domínio", "Ana", "ana@", TestData.randomPassword()),
			Arguments.of("e-mail com espaço no meio", "Ana", "ana souza@x.com", TestData.randomPassword()),
			Arguments.of("e-mail com 255 caracteres", "Ana", "${"a".repeat(249)}@x.com", TestData.randomPassword()),
			Arguments.of("senha com 7 caracteres", "Ana", TestData.uniqueEmail(), TestData.randomPassword(7)),
			Arguments.of("senha com 73 caracteres", "Ana", TestData.uniqueEmail(), TestData.randomPassword(73)),
			// 40 caracteres, 80 bytes em UTF-8: passa do limite do BCrypt (72 bytes).
			Arguments.of("senha com mais de 72 bytes", "Ana", TestData.uniqueEmail(), "é".repeat(40)),
			// 7 caracteres (14 unidades UTF-16): abaixo do mínimo, embora `length` dê 14.
			Arguments.of("senha com 7 caracteres fora do BMP", "Ana", TestData.uniqueEmail(), nonBmp.repeat(7)),
			// 19 caracteres, 76 bytes: dentro de 72 caracteres, mas acima do limite do BCrypt.
			Arguments.of("senha fora do BMP com mais de 72 bytes", "Ana", TestData.uniqueEmail(), nonBmp.repeat(19)),
			Arguments.of("nome com 121 caracteres fora do BMP", nonBmp.repeat(121), TestData.uniqueEmail(), TestData.randomPassword()),
		)

		/** Um caractere fora do plano básico (U+1F600), montado em tempo de execução. */
		private val nonBmp: String = String(Character.toChars(0x1F600))
	}
}
