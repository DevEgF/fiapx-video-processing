package com.fiapx.video

import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestInfrastructure
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.CompositeHealthDescriptor
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ApplicationSmokeTest : IntegrationTest() {

	@Autowired
	private lateinit var healthEndpoint: HealthEndpoint

	@Test
	fun `health endpoint reports UP`() {
		val response = get("/actuator/health")

		assertEquals(200, response.statusCode())
		assertEquals("UP", bodyOf(response)["status"].stringValue())
	}

	@Test
	fun `liveness and readiness groups used by the probes report UP`() {
		for (group in listOf("liveness", "readiness")) {
			val response = get("/actuator/health/$group")

			assertEquals(200, response.statusCode(), group)
			assertEquals("UP", bodyOf(response)["status"].stringValue(), group)
		}
	}

	@Test
	fun `readiness depends on the database and not on RabbitMQ, so a broker outage does not take the pods out of service`() {
		val readiness = healthEndpoint.healthForPath("readiness") as CompositeHealthDescriptor
		val components = readiness.components.orEmpty().keys

		assertTrue("db" in components, "componentes: $components")
		assertFalse("rabbit" in components, "componentes: $components")
	}

	@Test
	fun `readiness stays UP while RabbitMQ is down`() {
		TestInfrastructure.rabbit.withBrokerDown {
			val response = get("/actuator/health/readiness")

			assertEquals(200, response.statusCode())
			assertEquals("UP", bodyOf(response)["status"].stringValue())
		}
	}
}
