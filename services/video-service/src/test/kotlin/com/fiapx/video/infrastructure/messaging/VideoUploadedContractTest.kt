package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.domain.VideoUploaded
import com.fiapx.video.support.RepositoryRoot
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals

/**
 * O evento serializado tem exatamente os campos do exemplo canônico `contracts/events/video.uploaded.json`
 * (o mesmo arquivo que os outros serviços leem), com os mesmos valores quando o evento é montado dele.
 */
class VideoUploadedContractTest {

	private val json = JsonMapper.builder().build()
	private val serializer = OutboxEventSerializer(json)
	private val canonical = json.readTree(RepositoryRoot.text("contracts/events/video.uploaded.json"))

	private fun eventFromCanonical() = VideoUploaded(
		eventId = UUID.fromString(canonical["eventId"].stringValue()),
		occurredAt = Instant.parse(canonical["occurredAt"].stringValue()),
		videoId = UUID.fromString(canonical["videoId"].stringValue()),
		userId = UUID.fromString(canonical["userId"].stringValue()),
		userEmail = canonical["userEmail"].stringValue(),
		originalFilename = canonical["originalFilename"].stringValue(),
		storageKey = canonical["storageKey"].stringValue(),
	)

	@Test
	fun `the serialized event has exactly the fields of the canonical example`() {
		val serialized = json.readTree(serializer.serialize(eventFromCanonical()))

		assertEquals(canonical.propertyNames().toSet(), serialized.propertyNames().toSet())
	}

	@Test
	fun `the serialized event equals the canonical example, value by value`() {
		val serialized = json.readTree(serializer.serialize(eventFromCanonical()))

		assertEquals(canonical, serialized)
	}

	@Test
	fun `the routing key is the one the video process queue is bound to`() {
		assertEquals("video.uploaded", VideoUploaded.ROUTING_KEY)
	}

	@Test
	fun `the timestamp is ISO-8601 in UTC with milliseconds even when the instant has none`() {
		val event = eventFromCanonical().copy(occurredAt = Instant.parse("2026-11-23T14:05:12Z"))

		assertEquals("2026-11-23T14:05:12.000Z", json.readTree(serializer.serialize(event))["occurredAt"].stringValue())
	}
}
