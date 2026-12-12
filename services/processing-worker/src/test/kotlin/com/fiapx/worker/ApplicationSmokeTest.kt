package com.fiapx.worker

import com.fiapx.worker.support.TestData
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * O contexto sobe e o Actuator responde. Aqui não há broker nem armazenamento: o contêiner de escuta fica sem iniciar
 * e o indicador do RabbitMQ desligado (a prova com o broker real está no `WorkerFlowIT`); as credenciais do S3 são
 * geradas na hora porque o serviço não sobe sem elas.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationSmokeTest(@LocalServerPort private val port: Int) {

	companion object {
		@JvmStatic
		@DynamicPropertySource
		fun properties(registry: DynamicPropertyRegistry) {
			registry.add("app.storage.access-key") { TestData.randomToken() }
			registry.add("app.storage.secret-key") { TestData.randomToken(32) }
			registry.add("spring.rabbitmq.listener.simple.auto-startup") { "false" }
			registry.add("management.health.rabbit.enabled") { "false" }
		}
	}

	@Test
	fun `health endpoint reports UP`() {
		val response = RestClient.create("http://localhost:$port")
			.get()
			.uri("/actuator/health")
			.retrieve()
			.toEntity(String::class.java)

		assertEquals(200, response.statusCode.value())
		assertTrue(response.body!!.contains("\"status\":\"UP\""))
	}

	@Test
	fun `readiness does not depend on the broker and only health is exposed`() {
		val client = RestClient.create("http://localhost:$port")

		val readiness = client.get().uri("/actuator/health/readiness").retrieve().toEntity(String::class.java)
		val liveness = client.get().uri("/actuator/health/liveness").retrieve().toEntity(String::class.java)
		val env = client.get().uri("/actuator/env").exchange { _, response -> response.statusCode.value() }

		assertEquals(200, readiness.statusCode.value())
		assertEquals(200, liveness.statusCode.value())
		assertEquals(404, env)
	}
}
