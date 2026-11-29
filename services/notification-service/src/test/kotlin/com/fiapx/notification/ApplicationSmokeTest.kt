package com.fiapx.notification

import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.web.client.RestClient
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApplicationSmokeTest(@LocalServerPort private val port: Int) {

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
}
