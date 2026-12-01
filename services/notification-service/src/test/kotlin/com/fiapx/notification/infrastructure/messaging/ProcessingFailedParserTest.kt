package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.support.TestEvents
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

/** O leitor é rígido: qualquer defeito é [MalformedMessageException], e nada defeituoso vira e-mail. */
class ProcessingFailedParserTest {

	private val json = JsonMapper.builder().build()
	private val parser = ProcessingFailedParser(json)
	private val valid = TestEvents.canonicalText

	private fun with(field: String, value: Any?): ByteArray {
		val node = json.readTree(valid) as ObjectNode
		if (value == null) node.remove(field) else node.set(field, json.valueToTree(value))
		return json.writeValueAsBytes(node)
	}

	private fun assertMalformed(body: ByteArray) {
		assertThrows<MalformedMessageException> { parser.parse(body) }
	}

	@Test
	fun `a valid event is read field by field`() {
		val event = parser.parse(valid.toByteArray())

		assertEquals(UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"), event.videoId)
		assertEquals(UUID.fromString("e5f6a7b8-c9d0-4e1f-9a2b-3c4d5e6f7a81"), event.eventId)
		assertEquals(UUID.fromString("0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d"), event.userId)
		assertEquals(Instant.parse("2026-11-23T14:06:03.250Z"), event.occurredAt)
		assertEquals("ana.souza@example.com", event.userEmail)
		assertEquals("aula-01.mp4", event.originalFilename)
		assertEquals("Arquivo de vídeo corrompido: não foi possível extrair os quadros.", event.reason)
	}

	@Test
	fun `extra fields are ignored`() {
		parser.parse(with("novo", "campo"))
	}

	@Test
	fun `a body that is not a JSON object is malformed`() {
		assertMalformed("isto não é json".toByteArray())
		assertMalformed("[1,2]".toByteArray())
		assertMalformed("\"texto\"".toByteArray())
		assertMalformed(ByteArray(0))
		assertMalformed("{\"videoId\": ".toByteArray())
	}

	@ParameterizedTest
	@ValueSource(strings = ["eventId", "occurredAt", "videoId", "userId", "userEmail", "originalFilename", "reason"])
	fun `a missing, blank or non-text field is malformed`(field: String) {
		assertMalformed(with(field, null))
		assertMalformed(with(field, ""))
		assertMalformed(with(field, "   "))
		assertMalformed(with(field, 42))
	}

	@ParameterizedTest
	@ValueSource(strings = ["videoId", "userId", "eventId"])
	fun `an id that is not a canonical UUID is malformed`(field: String) {
		assertMalformed(with(field, "1-2-3-4-5"))
		assertMalformed(with(field, "não-é-uuid"))
		assertMalformed(with(field, "b7e0c3a452d14f088a9e1d2c3b4a5f60"))
	}

	@Test
	fun `a date that is not ISO-8601 is malformed`() {
		assertMalformed(with("occurredAt", "ontem"))
		assertMalformed(with("occurredAt", "23/11/2026 11:06"))
	}

	@ParameterizedTest
	@ValueSource(
		strings = [
			"ana@example.com,beto@example.com", "ana@example.com beto@example.com", "ana@example.com\nBcc: x@example.com",
			"ana@example.com\r\n", " ana@example.com", "ana@", "@example.com", "ana", "ana@example", "ana@@example.com",
			"ana;beto@example.com", "<ana@example.com>", "Ana <ana@example.com>", "\"ana\"@example.com", "ana@exa mple.com",
		],
	)
	fun `a user e-mail that is not one plausible address is malformed`(address: String) {
		assertMalformed(with("userEmail", address))
	}

	@Test
	fun `fields longer than their columns are malformed`() {
		assertMalformed(with("userEmail", "a".repeat(250) + "@example.com"))
		assertMalformed(with("originalFilename", "a".repeat(256)))
		assertMalformed(with("reason", "a".repeat(501)))
		parser.parse(with("originalFilename", "a".repeat(255)))
		parser.parse(with("reason", "a".repeat(500)))
	}

	@Test
	fun `the cadastro rule addresses are accepted`() {
		parser.parse(with("userEmail", "o'brien+filtro@sub.example.com.br"))
	}
}
