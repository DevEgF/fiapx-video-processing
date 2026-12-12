package com.fiapx.notification.application

import com.fiapx.notification.support.TestEvents
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FailureEmailComposerTest {

	private val composer = FailureEmailComposer()

	@Test
	fun `the recipient is the user e-mail`() {
		val event = TestEvents.failed(userEmail = "ana.souza@example.com")

		assertEquals("ana.souza@example.com", composer.compose(event).to)
	}

	@Test
	fun `the subject names the video`() {
		val message = composer.compose(TestEvents.failed(originalFilename = "aula-01.mp4"))

		assertEquals("Falha ao processar o vídeo aula-01.mp4", message.subject)
	}

	@Test
	fun `the body has the file name, the reason and the date of the event in the configured zone`() {
		val event = TestEvents.failed(
			originalFilename = "aula-01.mp4",
			reason = "O arquivo enviado não é um vídeo válido ou está corrompido.",
			occurredAt = Instant.parse("2026-11-23T14:06:03.250Z"),
		)

		val body = composer.compose(event).body

		assertTrue("aula-01.mp4" in body)
		assertTrue("Motivo: O arquivo enviado não é um vídeo válido ou está corrompido." in body)
		// 14:06 UTC é 11:06 em São Paulo (UTC-3, sem horário de verão).
		assertTrue("Data: 23/11/2026 11:06" in body)
	}

	@Test
	fun `the zone is configurable and the result depends only on the event`() {
		val event = TestEvents.failed(occurredAt = Instant.parse("2026-11-23T14:06:03.250Z"))

		val body = FailureEmailComposer(ZoneId.of("UTC")).compose(event).body

		assertTrue("Data: 23/11/2026 14:06" in body)
		assertEquals(composer.compose(event), composer.compose(event))
	}

	@Test
	fun `line breaks in the file name never reach the subject`() {
		val subject = composer.compose(TestEvents.failed(originalFilename = "video\r\nBcc: alguem@example.com\nfinal.mp4")).subject

		assertEquals("Falha ao processar o vídeo video Bcc: alguem@example.com final.mp4", subject)
		assertFalse(subject.contains('\r') || subject.contains('\n'))
	}

	@Test
	fun `control, format and separator characters are dropped from the subject and the body`() {
		val hostile = "a\u0000b\u202Ec\u200Bd\u2028e\u2029f\tg\u0085h.mp4"

		val message = composer.compose(TestEvents.failed(originalFilename = hostile, reason = "x\ny\u202Ez"))

		assertEquals("Falha ao processar o vídeo a b c d e f g h.mp4", message.subject)
		assertFalse(message.body.any { it.isISOControl() && it != '\n' })
		assertTrue("Motivo: x y z" in message.body)
		assertFalse(message.body.contains('\u202E'))
	}

	@Test
	fun `a long file name is cut at 100 characters in the subject only`() {
		val name = "a".repeat(120) + ".mp4"

		val message = composer.compose(TestEvents.failed(originalFilename = name))

		assertEquals("Falha ao processar o vídeo " + "a".repeat(100), message.subject)
		assertTrue(name in message.body)
	}

	@Test
	fun `the cut counts characters, not UTF-16 units, and never splits a pair`() {
		val name = "🎥".repeat(150)

		val subject = composer.compose(TestEvents.failed(originalFilename = name)).subject

		assertEquals("Falha ao processar o vídeo " + "🎥".repeat(100), subject)
	}

	@Test
	fun `a file name with nothing printable gets a placeholder`() {
		val message = composer.compose(TestEvents.failed(originalFilename = "\r\n\u0000"))

		assertEquals("Falha ao processar o vídeo (sem nome)", message.subject)
	}
}
