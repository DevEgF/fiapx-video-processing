package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.application.FailureEmailComposer
import com.fiapx.notification.support.TestEvents
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import kotlin.test.assertEquals

/**
 * O evento consumido é o do exemplo canônico `contracts/events/video.processing.failed.json` (o mesmo arquivo que os outros
 * serviços leem): o leitor o aceita inteiro e entende cada campo do contrato.
 */
class ProcessingFailedContractTest {

	private val json = JsonMapper.builder().build()
	private val canonical = json.readTree(TestEvents.canonicalText)

	@Test
	fun `the canonical example is read and every contract field reaches the event`() {
		val event = ProcessingFailedParser(json).parse(TestEvents.canonicalText.toByteArray())

		assertEquals(canonical["eventId"].stringValue(), event.eventId.toString())
		assertEquals(canonical["occurredAt"].stringValue(), event.occurredAt.toString())
		assertEquals(canonical["videoId"].stringValue(), event.videoId.toString())
		assertEquals(canonical["userId"].stringValue(), event.userId.toString())
		assertEquals(canonical["userEmail"].stringValue(), event.userEmail)
		assertEquals(canonical["originalFilename"].stringValue(), event.originalFilename)
		assertEquals(canonical["reason"].stringValue(), event.reason)
	}

	@Test
	fun `the contract has exactly the fields the event reads`() {
		assertEquals(
			setOf("eventId", "occurredAt", "videoId", "userId", "userEmail", "originalFilename", "reason"),
			canonical.propertyNames().toSet(),
		)
	}

	@Test
	fun `the e-mail of the canonical example names the file and the reason`() {
		val event = ProcessingFailedParser(json).parse(TestEvents.canonicalText.toByteArray())

		val message = FailureEmailComposer().compose(event)

		assertEquals("ana.souza@example.com", message.to)
		assertEquals("Falha ao processar o vídeo aula-01.mp4", message.subject)
		assertEquals(true, "Arquivo de vídeo corrompido: não foi possível extrair os quadros." in message.body)
	}

	@Test
	fun `the routing key is the one the notification queue is bound to`() {
		assertEquals("video.processing.failed", com.fiapx.notification.domain.ProcessingFailed.ROUTING_KEY)
	}
}
