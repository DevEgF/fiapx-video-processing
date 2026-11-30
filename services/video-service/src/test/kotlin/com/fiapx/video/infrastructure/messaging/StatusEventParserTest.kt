package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.ProcessingCompleted
import com.fiapx.video.domain.ProcessingFailureReported
import com.fiapx.video.domain.ProcessingStarted
import com.fiapx.video.support.RepositoryRoot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.json.JsonMapper
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A leitura das mensagens de `video.status` e da `video.process.dlq`, contra os exemplos canônicos de `contracts/events`. */
class StatusEventParserTest {

	private val json = JsonMapper.builder().build()
	private val parser = StatusEventParser(json)
	private val deadLetterParser = DeadLetterParser(json)

	private fun canonical(name: String) = RepositoryRoot.text("contracts/events/$name.json")

	private fun completed(overrides: Map<String, Any?> = emptyMap(), remove: Set<String> = emptySet()): ByteArray {
		val fields = json.readValue(canonical("video.processing.completed"), MutableMap::class.java).toMutableMap()
		fields.putAll(overrides)
		remove.forEach { fields.remove(it) }
		return json.writeValueAsBytes(fields)
	}

	@Test
	fun `the canonical started example is a ProcessingStarted`() {
		val event = parser.parse("video.processing.started", canonical("video.processing.started").toByteArray())

		assertEquals(ProcessingStarted(UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"), UUID.fromString("c2d3e4f5-a6b7-4c8d-9e0f-1a2b3c4d5e6f")), event)
	}

	@Test
	fun `the canonical completed example is a ProcessingCompleted with the zip key and the frame count`() {
		val event = assertIs<ProcessingCompleted>(parser.parse("video.processing.completed", canonical("video.processing.completed").toByteArray()))

		assertEquals(UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"), event.videoId)
		assertEquals("outputs/b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60/frames.zip", event.zipKey)
		assertEquals(128, event.frameCount)
	}

	@Test
	fun `the canonical failed example is a ProcessingFailureReported with the reason`() {
		val event = assertIs<ProcessingFailureReported>(parser.parse("video.processing.failed", canonical("video.processing.failed").toByteArray()))

		assertEquals("Arquivo de vídeo corrompido: não foi possível extrair os quadros.", event.reason)
	}

	@Test
	fun `unknown fields are ignored`() {
		val body = completed(overrides = mapOf("campoNovo" to "x"))

		assertIs<ProcessingCompleted>(parser.parse("video.processing.completed", body))
	}

	@Test
	fun `an unexpected routing key is malformed`() {
		assertThrows<MalformedMessageException> { parser.parse("video.processing.weird", canonical("video.processing.started").toByteArray()) }
		assertThrows<MalformedMessageException> { parser.parse(null, canonical("video.processing.started").toByteArray()) }
		assertThrows<MalformedMessageException> { parser.parse("video.uploaded", canonical("video.uploaded").toByteArray()) }
	}

	@Test
	fun `a body that is not a JSON object is malformed`() {
		for (body in listOf("", "isto não é json", "[1,2]", "\"texto\"", "null", "{")) {
			assertThrows<MalformedMessageException>(body) { parser.parse("video.processing.started", body.toByteArray()) }
		}
	}

	@Test
	fun `only what the transition uses is required, so a final event is never lost for a missing extra field`() {
		for (field in listOf("zipSizeBytes", "durationMs", "userId", "userEmail", "originalFilename", "eventId", "occurredAt")) {
			assertIs<ProcessingCompleted>(parser.parse("video.processing.completed", completed(remove = setOf(field))), "sem $field")
		}
		assertIs<ProcessingCompleted>(parser.parse("video.processing.completed", completed(mapOf("zipSizeBytes" to "muitos", "eventId" to "x"))))
		assertIs<ProcessingStarted>(parser.parse("video.processing.started", """{"videoId":"b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"}""".toByteArray()))
	}

	@Test
	fun `a missing or badly typed field of the transition is malformed`() {
		for (field in listOf("videoId", "zipKey", "frameCount")) {
			assertThrows<MalformedMessageException>("sem $field") { parser.parse("video.processing.completed", completed(remove = setOf(field))) }
		}
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("zipKey" to " "))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("zipKey" to 5))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("frameCount" to "128"))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("frameCount" to 1.5))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("frameCount" to -1))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("frameCount" to 5_000_000_000L))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("zipKey" to "z".repeat(401)))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.started", """{"eventId":"c2d3e4f5-a6b7-4c8d-9e0f-1a2b3c4d5e6f"}""".toByteArray()) }
	}

	@Test
	fun `a failed event without a usable reason gets the default text instead of being rejected`() {
		for (body in listOf("""{"videoId":"b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"}""", """{"videoId":"b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60","reason":"  "}""", """{"videoId":"b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60","reason":7}""")) {
			val event = assertIs<ProcessingFailureReported>(parser.parse("video.processing.failed", body.toByteArray()), body)

			assertEquals("Falha no processamento do vídeo.", event.reason, body)
		}
	}

	@Test
	fun `only the canonical UUID form is accepted for the video id`() {
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("videoId" to "1-2-3-4-5"))) }
		assertThrows<MalformedMessageException> { parser.parse("video.processing.completed", completed(mapOf("videoId" to "b7e0c3a452d14f088a9e1d2c3b4a5f60"))) }
		assertIs<ProcessingCompleted>(
			parser.parse("video.processing.completed", completed(mapOf("videoId" to "B7E0C3A4-52D1-4F08-8A9E-1D2C3B4A5F60"))),
		)
	}

	@Test
	fun `the dead letter parser reads the video id of the original video uploaded message`() {
		assertEquals(UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"), deadLetterParser.videoIdOf(canonical("video.uploaded").toByteArray()))
	}

	@Test
	fun `the dead letter parser only needs the video id, so a trimmed message still names its video`() {
		assertEquals(UUID.fromString("b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"), deadLetterParser.videoIdOf("""{"videoId":"b7e0c3a4-52d1-4f08-8a9e-1d2c3b4a5f60"}""".toByteArray()))
	}

	@Test
	fun `the dead letter parser rejects unreadable bodies, missing ids and ids in another format`() {
		for (body in listOf("", "lixo", "[]", "{}", """{"videoId":null}""", """{"videoId":42}""", """{"videoId":"nao-e-uuid"}""", """{"videoId":"1-2-3-4-5"}""")) {
			assertThrows<MalformedMessageException>(body) { deadLetterParser.videoIdOf(body.toByteArray()) }
		}
	}
}
