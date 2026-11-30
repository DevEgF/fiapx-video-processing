package com.fiapx.auth.infrastructure.jwt

import com.fiapx.auth.support.TestRsaKeys
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.security.interfaces.RSAPublicKey
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@ExtendWith(OutputCaptureExtension::class)
class JwtKeyConfigurationTest {

	private val contextRunner = ApplicationContextRunner().withUserConfiguration(JwtKeyConfiguration::class.java)

	@Test
	fun `the application does not start without key configuration`() {
		contextRunner.run { context ->
			val failure = assertNotNull(context.startupFailure)
			assertContains(rootCause(failure).message!!, "app.jwt.private-key-location")
		}
	}

	@Test
	fun `the application does not start with only one of the two key locations`() {
		val files = TestRsaKeys.writePemFiles()

		contextRunner.withPropertyValues("app.jwt.private-key-location=file:${files.privateKey}").run { context ->
			val failure = assertNotNull(context.startupFailure)
			assertContains(rootCause(failure).message!!, "app.jwt.public-key-location")
		}
	}

	@Test
	fun `loads the PEM pair and uses the RFC 7638 thumbprint as kid`() {
		val keyPair = TestRsaKeys.generateKeyPair()
		val files = TestRsaKeys.writePemFiles(keyPair)

		contextRunner.withPropertyValues(
			"app.jwt.private-key-location=file:${files.privateKey}",
			"app.jwt.public-key-location=file:${files.publicKey}",
		).run { context ->
			val key = context.getBean(RSAKey::class.java)
			assertTrue(key.isPrivate)
			assertEquals(keyPair.public as RSAPublicKey, key.toRSAPublicKey())
			assertEquals(key.computeThumbprint().toString(), key.keyID)
			assertEquals(KeyUse.SIGNATURE, key.keyUse)
			assertEquals(JWSAlgorithm.RS256, key.algorithm)
		}
	}

	@Test
	fun `the kid stays the same when the same pair is loaded again`() {
		val files = TestRsaKeys.writePemFiles()
		val properties = arrayOf(
			"app.jwt.private-key-location=file:${files.privateKey}",
			"app.jwt.public-key-location=file:${files.publicKey}",
		)
		var firstKid: String? = null

		contextRunner.withPropertyValues(*properties).run { firstKid = it.getBean(RSAKey::class.java).keyID }
		contextRunner.withPropertyValues(*properties).run { assertEquals(firstKid, it.getBean(RSAKey::class.java).keyID) }
	}

	@Test
	fun `the application does not start when the public key is not the pair of the private key`() {
		val privateFrom = TestRsaKeys.writePemFiles()
		val publicFrom = TestRsaKeys.writePemFiles()

		contextRunner.withPropertyValues(
			"app.jwt.private-key-location=file:${privateFrom.privateKey}",
			"app.jwt.public-key-location=file:${publicFrom.publicKey}",
		).run { context ->
			val failure = assertNotNull(context.startupFailure)
			assertContains(rootCause(failure).message!!, "não formam um par")
		}
	}

	@Test
	fun `the ephemeral key generates a pair in memory and logs a warning`(output: CapturedOutput) {
		contextRunner.withPropertyValues("app.jwt.ephemeral-key=true").run { context ->
			val key = context.getBean(RSAKey::class.java)
			assertTrue(key.isPrivate)
			assertEquals(2048, key.size())
			assertEquals(key.computeThumbprint().toString(), key.keyID)
		}
		assertContains(output.out, "app.jwt.ephemeral-key=true")
	}

	private fun rootCause(failure: Throwable): Throwable = generateSequence(failure) { it.cause }.last()
}
