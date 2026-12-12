package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.support.TestInfrastructure
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

/**
 * A topologia canônica importada no RabbitMQ de teste: as duas filas de eventos do video-service não têm limite de
 * entregas (um evento não pode ser descartado pelo broker depois de uma queda longa do banco); as outras três mantêm o
 * `x-delivery-limit` próprio e continuam com 3 entregas.
 */
class TopologyPoliciesTest {

	@Test
	fun `video status and video process dlq have an unlimited delivery policy and the other queues have none`() {
		val effective = listOf("video.process", "video.process.dlq", "video.status", "video.notification", "video.notification.dlq")
			.associateWith { TestInfrastructure.rabbit.effectivePolicy(it) }

		assertEquals(-1, effective.getValue("video.status")?.get("delivery-limit")?.asInt())
		assertEquals(-1, effective.getValue("video.process.dlq")?.get("delivery-limit")?.asInt())
		assertEquals(null, effective.getValue("video.process"))
		assertEquals(null, effective.getValue("video.notification"))
		assertEquals(null, effective.getValue("video.notification.dlq"))
	}
}
