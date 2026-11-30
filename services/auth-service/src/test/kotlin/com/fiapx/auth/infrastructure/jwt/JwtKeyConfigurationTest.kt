package com.fiapx.auth.infrastructure.jwt

import ch.qos.logback.classic.Level
import com.fiapx.auth.support.LogCapture
import com.fiapx.auth.support.TestRsaKeys
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.assertj.AssertableApplicationContext
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import java.security.interfaces.RSAPublicKey
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class JwtKeyConfigurationTest {

	private val contextRunner = ApplicationContextRunner().withUserConfiguration(JwtKeyConfiguration::class.java)

	@Test
	fun `the application does not start without key configuration`() {
		assertContains(startupFailureMessage(contextRunner), "app.jwt.private-key-location")
	}

	@Test
	fun `the application does not start with only one of the two key locations`() {
		val files = TestRsaKeys.writePemFiles()

		val message = startupFailureMessage(contextRunner.withPropertyValues("app.jwt.private-key-location=file:${files.privateKey}"))

		assertContains(message, "app.jwt.public-key-location")
	}

	@Test
	fun `loads the PEM pair and uses the RFC 7638 thumbprint as kid`() {
		val keyPair = TestRsaKeys.generateKeyPair()
		val files = TestRsaKeys.writePemFiles(keyPair)

		contextRunner.withPropertyValues(*locations(files)).run { context ->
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
		val properties = locations(TestRsaKeys.writePemFiles())
		var firstKid: String? = null

		contextRunner.withPropertyValues(*properties).run { firstKid = it.getBean(RSAKey::class.java).keyID }
		contextRunner.withPropertyValues(*properties).run { assertEquals(firstKid, it.getBean(RSAKey::class.java).keyID) }
	}

	@Test
	fun `the application does not start when the public key is not the pair of the private key`() {
		val privateFrom = TestRsaKeys.writePemFiles()
		val publicFrom = TestRsaKeys.writePemFiles()

		val message = startupFailureMessage(
			contextRunner.withPropertyValues(
				"app.jwt.private-key-location=file:${privateFrom.privateKey}",
				"app.jwt.public-key-location=file:${publicFrom.publicKey}",
			),
		)

		assertContains(message, "não formam um par")
	}

	@Test
	fun `the application does not start with a key shorter than 2048 bits`() {
		val files = TestRsaKeys.writePemFiles(TestRsaKeys.generateKeyPair(bits = 1024))

		val message = startupFailureMessage(contextRunner.withPropertyValues(*locations(files)))

		assertContains(message, "2048 bits")
	}

	@Test
	fun `the ephemeral key generates a pair in memory and logs a warning`() {
		val warnings = LogCapture.capturing(JwtKeyConfiguration::class.java.name) { logs ->
			contextRunner.withPropertyValues("app.jwt.ephemeral-key=true").run { context ->
				val key = context.getBean(RSAKey::class.java)
				assertTrue(key.isPrivate)
				assertEquals(2048, key.size())
				assertEquals(key.computeThumbprint().toString(), key.keyID)
			}
			logs.events
		}

		val warning = warnings.single()
		assertEquals(Level.WARN, warning.level)
		assertContains(warning.formattedMessage, "app.jwt.ephemeral-key=true")
	}

	private fun locations(files: TestRsaKeys.PemFiles) = arrayOf(
		"app.jwt.private-key-location=file:${files.privateKey}",
		"app.jwt.public-key-location=file:${files.publicKey}",
	)

	/**
	 * Sobe o contexto esperando falha e devolve a mensagem da causa raiz. O WARN que o Spring registra
	 * ao cancelar a subida é capturado (e conferido) para não sujar a saída dos testes.
	 */
	private fun startupFailureMessage(runner: ApplicationContextRunner): String =
		LogCapture.capturing(AnnotationConfigApplicationContext::class.java.name) { logs ->
			var failure: Throwable? = null
			runner.run { context: AssertableApplicationContext -> failure = context.startupFailure }
			assertTrue(logs.events.any { it.level == Level.WARN }, "o Spring registra o cancelamento da subida")
			rootCause(assertNotNull(failure, "a aplicação deveria falhar ao subir")).message!!
		}

	private fun rootCause(failure: Throwable): Throwable = generateSequence(failure) { it.cause }.last()
}
