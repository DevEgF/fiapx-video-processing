package com.fiapx.auth.application

import com.fiapx.auth.domain.InvalidCredentialsException
import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.infrastructure.jwt.JwtProperties
import com.fiapx.auth.infrastructure.jwt.JwtTokenIssuer
import com.fiapx.auth.infrastructure.security.BCryptPasswordHasher
import com.fiapx.auth.support.InMemoryUserRepository
import com.fiapx.auth.support.TestData
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.RSASSAVerifier
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LoginUseCaseTest {

	private val issuedAt = Instant.parse("2026-11-29T12:00:00Z")
	private val clock = Clock.fixed(issuedAt, ZoneOffset.UTC)
	private val signingKey = RSAKeyGenerator(2048).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256)
		.keyIDFromThumbprint(true).generate()
	private val users = InMemoryUserRepository()
	private val hasher = RecordingPasswordHasher(BCryptPasswordHasher(strength = 4))
	private val registerUser = RegisterUserUseCase(users, hasher, clock)
	private val useCase = LoginUseCase(users, hasher, JwtTokenIssuer(signingKey, JwtProperties(), clock))

	@Test
	fun `right credentials give an RS256 token with the user claims, issuer and one hour of validity`() {
		val password = TestData.randomPassword()
		val user = registerUser.register("Ana Souza", "ana@x.com", password)

		val token = useCase.login("ana@x.com", password)

		assertEquals(3600, token.expiresInSeconds)
		val jwt = SignedJWT.parse(token.value)
		assertEquals(JWSAlgorithm.RS256, jwt.header.algorithm)
		assertEquals(signingKey.keyID, jwt.header.keyID)
		assertTrue(jwt.verify(RSASSAVerifier(signingKey.toRSAPublicKey())), "assinatura confere com a chave pública")
		val claims = jwt.jwtClaimsSet
		assertEquals(user.id.toString(), claims.subject)
		assertEquals("ana@x.com", claims.getStringClaim("email"))
		assertEquals("Ana Souza", claims.getStringClaim("name"))
		assertEquals("fiapx-auth", claims.issuer)
		assertEquals(Date.from(issuedAt), claims.issueTime)
		assertEquals(Date.from(issuedAt.plusSeconds(3600)), claims.expirationTime)
	}

	@Test
	fun `the e-mail of the login is normalized like the one of the registration`() {
		val password = TestData.randomPassword()
		registerUser.register("Ana", "ana@x.com", password)

		val token = useCase.login("  ANA@x.com ", password)

		assertEquals("ana@x.com", SignedJWT.parse(token.value).jwtClaimsSet.getStringClaim("email"))
	}

	@Test
	fun `wrong password and unknown e-mail fail exactly the same way`() {
		registerUser.register("Ana", "ana@x.com", TestData.randomPassword())

		val wrongPassword = assertFailsWith<InvalidCredentialsException> { useCase.login("ana@x.com", TestData.randomPassword()) }
		val unknownEmail = assertFailsWith<InvalidCredentialsException> { useCase.login("ninguem@x.com", TestData.randomPassword()) }

		assertEquals(wrongPassword.message, unknownEmail.message)
		assertEquals(wrongPassword::class, unknownEmail::class)
	}

	@Test
	fun `an unknown e-mail is still compared against a fixed BCrypt hash, with the same cost as the real ones`() {
		val realHash = registerUser.register("Ana", "ana@x.com", TestData.randomPassword()).passwordHash
		hasher.comparedHashes.clear()

		assertFailsWith<InvalidCredentialsException> { useCase.login("ninguem@x.com", TestData.randomPassword()) }
		assertFailsWith<InvalidCredentialsException> { useCase.login("outra@x.com", TestData.randomPassword()) }

		assertEquals(2, hasher.comparedHashes.size, "uma comparação por tentativa, mesmo sem usuário")
		val fixedHash = hasher.comparedHashes.first()
		assertEquals(fixedHash, hasher.comparedHashes.last(), "o hash de comparação é sempre o mesmo")
		assertNotEquals(realHash, fixedHash)
		assertEquals(realHash.substring(0, 7), fixedHash.substring(0, 7), "mesma versão e custo do BCrypt")
	}

	@Test
	fun `a password longer than the BCrypt limit is just a wrong password`() {
		registerUser.register("Ana", "ana@x.com", TestData.randomPassword())

		assertFailsWith<InvalidCredentialsException> { useCase.login("ana@x.com", TestData.randomPassword(100)) }
	}

	/** Usa o BCrypt de verdade e guarda os hashes contra os quais cada senha foi comparada. */
	private class RecordingPasswordHasher(private val delegate: PasswordHasher) : PasswordHasher {
		val comparedHashes = mutableListOf<String>()

		override fun hash(rawPassword: String): String = delegate.hash(rawPassword)

		override fun matches(rawPassword: String, passwordHash: String): Boolean {
			comparedHashes += passwordHash
			return delegate.matches(rawPassword, passwordHash)
		}
	}
}
