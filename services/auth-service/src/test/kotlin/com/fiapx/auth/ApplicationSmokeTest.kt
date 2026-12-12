package com.fiapx.auth

import com.fiapx.auth.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.CompositeHealthDescriptor
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint
import kotlin.test.assertEquals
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
	fun `readiness depends on the database`() {
		val readiness = healthEndpoint.healthForPath("readiness") as CompositeHealthDescriptor
		val components = readiness.components.orEmpty().keys

		assertTrue("db" in components, "componentes: $components")
	}
}
