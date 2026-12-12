package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.domain.ProcessingCompleted
import com.fiapx.worker.domain.ProcessingEvent
import com.fiapx.worker.domain.ProcessingFailed
import com.fiapx.worker.domain.ProcessingStarted
import com.fiapx.worker.support.RepositoryRoot
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

/**
 * Os três eventos publicados têm exatamente os campos, e os valores, dos exemplos canônicos de `contracts/events`
 * (os mesmos arquivos que os outros serviços leem); o evento consumido é lido do exemplo `video.uploaded.json`.
 */
class EventContractTest {

	private val json = JsonMapper.builder().build()
	private val serializer = EventSerializer(json)

	private fun canonical(name: String): JsonNode = json.readTree(RepositoryRoot.text("contracts/events/$name.json"))

	private fun JsonNode.uuid(field: String) = UUID.fromString(this[field].stringValue())
	private fun JsonNode.instant(field: String) = Instant.parse(this[field].stringValue())

	private fun started(c: JsonNode) = ProcessingStarted(c.uuid("eventId"), c.instant("occurredAt"), c.uuid("videoId"))

	private fun completed(c: JsonNode) = ProcessingCompleted(
		c.uuid("eventId"), c.instant("occurredAt"), c.uuid("videoId"), c.uuid("userId"), c["userEmail"].stringValue(),
		c["originalFilename"].stringValue(), c["zipKey"].stringValue(), c["frameCount"].asInt(), c["zipSizeBytes"].asLong(),
		c["durationMs"].asLong(),
	)

	private fun failed(c: JsonNode) = ProcessingFailed(
		c.uuid("eventId"), c.instant("occurredAt"), c.uuid("videoId"), c.uuid("userId"), c["userEmail"].stringValue(),
		c["originalFilename"].stringValue(), c["reason"].stringValue(),
	)

	private fun assertMatchesCanonical(name: String, event: ProcessingEvent) {
		val expected = canonical(name)
		val actual = json.readTree(serializer.serialize(event))

		assertEquals(expected.propertyNames().toSet(), actual.propertyNames().toSet(), "campos de $name")
		assertEquals(expected, actual, "valores de $name")
	}

	@Test
	fun `video processing started has the fields and values of the canonical example`() =
		assertMatchesCanonical("video.processing.started", started(canonical("video.processing.started")))

	@Test
	fun `video processing completed has the fields and values of the canonical example`() =
		assertMatchesCanonical("video.processing.completed", completed(canonical("video.processing.completed")))

	@Test
	fun `video processing failed has the fields and values of the canonical example`() =
		assertMatchesCanonical("video.processing.failed", failed(canonical("video.processing.failed")))

	@Test
	fun `the routing keys are the ones the queues are bound to`() {
		assertEquals("video.processing.started", started(canonical("video.processing.started")).routingKey)
		assertEquals("video.processing.completed", completed(canonical("video.processing.completed")).routingKey)
		assertEquals("video.processing.failed", failed(canonical("video.processing.failed")).routingKey)
	}

	@Test
	fun `the timestamp is ISO-8601 in UTC with milliseconds even when the instant has none`() {
		val event = started(canonical("video.processing.started")).copy(occurredAt = Instant.parse("2026-11-23T14:05:12Z"))

		assertEquals("2026-11-23T14:05:12.000Z", json.readTree(serializer.serialize(event))["occurredAt"].stringValue())
	}

	@Test
	fun `the consumed event is read from the canonical example`() {
		val c = canonical("video.uploaded")

		val event = VideoUploadedParser(json).parse(c.toString().toByteArray())

		assertEquals(c.uuid("eventId"), event.eventId)
		assertEquals(c.instant("occurredAt"), event.occurredAt)
		assertEquals(c.uuid("videoId"), event.videoId)
		assertEquals(c.uuid("userId"), event.userId)
		assertEquals(c["userEmail"].stringValue(), event.userEmail)
		assertEquals(c["originalFilename"].stringValue(), event.originalFilename)
		assertEquals(c["storageKey"].stringValue(), event.storageKey)
		assertEquals("video.uploaded", com.fiapx.worker.domain.VideoUploaded.ROUTING_KEY)
	}

	@Test
	fun `unknown extra fields in the consumed event are ignored`() {
		val body = canonical("video.uploaded").toString().replaceFirst("{", """{"novo":"campo",""")

		VideoUploadedParser(json).parse(body.toByteArray())
	}

	@Test
	fun `an uppercase canonical UUID is accepted`() {
		val body = canonical("video.uploaded").toString().replace(canonical("video.uploaded")["eventId"].stringValue(), canonical("video.uploaded")["eventId"].stringValue().uppercase())

		VideoUploadedParser(json).parse(body.toByteArray())
	}

	@Test
	fun `a message that is not a valid video uploaded event is malformed`() {
		val parser = VideoUploadedParser(json)
		val valid = canonical("video.uploaded")
		fun edited(change: ObjectNode.() -> Unit): ByteArray = (valid.deepCopy() as ObjectNode).apply(change).toString().toByteArray()
		val broken = listOf(
			"{nao é json".toByteArray(),
			ByteArray(0),
			"[]".toByteArray(),
			"null".toByteArray(),
			byteArrayOf(0x7f, 0x00, 0x01),
		) + listOf("eventId", "occurredAt", "videoId", "userId", "userEmail", "originalFilename", "storageKey").map { field ->
			edited { remove(field) }
		} + listOf(
			"videoId" to "123",
			"userId" to "não-uuid",
			"eventId" to "",
			"occurredAt" to "ontem",
			"storageKey" to "  ",
			"userEmail" to "",
			"eventId" to "1-2-3-4-5",
			"userId" to "1-2-3-4-5",
			"videoId" to "1-2-3-4-5",
			"userId" to "0A1B2C3D4E5F4A6B8C7D9E0F1A2B3C4D",
			// storageKey fora do contrato 3.5 (outro vídeo, outro prefixo, nome fora do padrão, caminho relativo):
			"storageKey" to "uploads/${UUID.randomUUID()}/source.mp4",
			"storageKey" to "outputs/${valid.uuid("videoId")}/frames.zip",
			"storageKey" to "uploads/${valid.uuid("videoId")}/outro.mp4",
			"storageKey" to "uploads/${valid.uuid("videoId")}/source.mp4/../../x",
			"storageKey" to "/uploads/${valid.uuid("videoId")}/source.mp4",
		).map { (field, value) -> edited { put(field, value) } } + listOf(
			edited { put("videoId", 42) },
			edited { putNull("storageKey") },
		)

		for (body in broken) {
			assertThrows<MalformedMessageException>(String(body)) { parser.parse(body) }
		}
	}
}
