package com.fiapx.auth.presentation

import com.fiapx.auth.support.IntegrationTest
import com.fiapx.auth.support.TestData
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `/actuator/prometheus` está aberto como o `health` e nada além deles é exposto pelo Actuator. */
class MetricsEndpointTest : IntegrationTest() {

	@Test
	fun `the Prometheus endpoint answers without a token, in text format, with the application label`() {
		register("Ana Souza", TestData.uniqueEmail(), TestData.randomPassword())

		val response = get("/actuator/prometheus")

		assertEquals(200, response.statusCode())
		assertTrue(response.headers().firstValue("Content-Type").get().startsWith("text/plain"))
		assertTrue(response.body().contains("application=\"auth-service\""), "rótulo application ausente")
		assertTrue(response.body().contains("http_server_requests_seconds_count"), "métrica HTTP ausente")
		assertTrue(response.body().contains("jvm_memory_used_bytes"), "métrica da JVM ausente")
	}

	@Test
	fun `no other Actuator endpoint is reachable`() {
		for (path in listOf("/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info")) {
			assertNotEquals(200, get(path).statusCode(), path)
		}
	}
}
