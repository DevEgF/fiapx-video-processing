package com.fiapx.notification

import com.fiapx.notification.support.IntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.health.actuate.endpoint.HealthEndpointGroups
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A aplicação sobe contra o PostgreSQL, o RabbitMQ e o SMTP reais e expõe só as sondas de saúde. */
class ApplicationSmokeTest : IntegrationTest() {

	@Autowired
	private lateinit var healthGroups: HealthEndpointGroups

	@Test
	fun `liveness and readiness report UP`() {
		assertEquals(200, get("/actuator/health/liveness").statusCode())
		val readiness = get("/actuator/health/readiness")
		assertEquals(200, readiness.statusCode())
		assertTrue(readiness.body().contains("\"status\":\"UP\""))
	}

	@Test
	fun `readiness depends on the database only, not on the broker or the mail server`() {
		val readiness = checkNotNull(healthGroups.get("readiness"))

		assertTrue(readiness.isMember("db"))
		assertTrue(readiness.isMember("readinessState"))
		assertFalse(readiness.isMember("rabbit"))
		assertFalse(readiness.isMember("mail"))
	}

	@Test
	fun `nothing but the health endpoint is exposed`() {
		assertEquals(404, get("/actuator/env").statusCode())
		assertEquals(404, get("/notifications").statusCode())
	}
}
