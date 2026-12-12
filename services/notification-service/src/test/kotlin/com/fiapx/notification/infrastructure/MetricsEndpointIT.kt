package com.fiapx.notification.infrastructure

import com.fiapx.notification.support.Eventually
import com.fiapx.notification.support.IntegrationTest
import com.fiapx.notification.support.TestEvents
import com.fiapx.notification.support.TestInfrastructure
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `/actuator/prometheus` com o contador de avisos, lido por HTTP depois de o fluxo real rodar. */
class MetricsEndpointIT : IntegrationTest() {

	private val rabbit get() = TestInfrastructure.rabbit

	@BeforeEach
	fun cleanQueues() {
		rabbit.purge("video.notification")
		rabbit.purge("video.notification.dlq")
	}

	private fun scrape(result: String): Double? {
		val response = get("/actuator/prometheus")
		assertEquals(200, response.statusCode())
		val prefix = "fiapx_notifications_sent_total{application=\"notification-service\",result=\"$result\"}"
		return response.body().lineSequence().firstOrNull { it.startsWith(prefix) }?.substringAfterLast(' ')?.toDouble()
	}

	private fun publish(payload: String) = check(rabbit.publish("fiapx.video", "video.processing.failed", payload)) { "nenhuma fila recebeu o evento" }

	@Test
	fun `every result of the counter exists from startup, with value zero or more`() {
		for (result in listOf("sent", "duplicate", "failed")) {
			assertTrue((scrape(result) ?: -1.0) >= 0.0, "série result=$result ausente")
		}
	}

	@Test
	fun `a failure event counts as sent and the same event again counts as duplicate`() {
		val sentBefore = scrape("sent")!!
		val duplicateBefore = scrape("duplicate")!!
		val payload = TestEvents.payload(TestEvents.failed())

		publish(payload)
		Eventually.await("o aviso não foi contado como enviado") { scrape("sent") == sentBefore + 1 }
		publish(payload)
		Eventually.await("o repetido não foi contado como duplicate") { scrape("duplicate") == duplicateBefore + 1 }

		assertEquals(sentBefore + 1, scrape("sent"))
	}

	@Test
	fun `the endpoint is open and no other Actuator endpoint is reachable`() {
		assertEquals(200, get("/actuator/prometheus").statusCode())
		for (path in listOf("/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info")) {
			assertNotEquals(200, get(path).statusCode(), path)
		}
	}
}
