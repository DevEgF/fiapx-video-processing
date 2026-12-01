package com.fiapx.video.presentation

import com.fiapx.video.support.Eventually
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestJwt
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `/actuator/prometheus` aberto como o `health`, com as métricas de negócio do serviço de vídeos. */
class MetricsEndpointTest : IntegrationTest() {

	private val token = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail("ana"))

	/** Valor da série que começa com [prefix] (nome e rótulos) no texto do Prometheus, ou null se não existe. */
	private fun scrape(prefix: String): Double? {
		val response = get("/actuator/prometheus")
		assertEquals(200, response.statusCode())
		return response.body().lineSequence().firstOrNull { it.startsWith(prefix) }?.substringAfterLast(' ')?.toDouble()
	}

	@Test
	fun `an accepted upload increments the uploaded counter and leaves a pending outbox row`() {
		val series = "fiapx_videos_uploaded_total{application=\"video-service\"}"
		val pending = "fiapx_outbox_pending{application=\"video-service\"}"
		val before = scrape(series) ?: 0.0
		val pendingBefore = scrape(pending)?.takeIf { !it.isNaN() } ?: 0.0

		assertEquals(202, upload(token, "aula-01.mp4", TestData.randomBytes(1024)).statusCode())

		assertEquals(before + 1, scrape(series))
		// O medidor do outbox atualiza em segundo plano, a cada poucos segundos.
		Eventually.await("o outbox pendente deveria ter crescido") { (scrape(pending) ?: -1.0) >= pendingBefore + 1 }
	}

	@Test
	fun `a rejected upload does not count as uploaded`() {
		val series = "fiapx_videos_uploaded_total{application=\"video-service\"}"
		val before = scrape(series) ?: 0.0

		assertEquals(400, upload(token, "notas.txt", "texto".toByteArray()).statusCode())

		assertEquals(before, scrape(series) ?: 0.0)
	}

	@Test
	fun `the endpoint needs no token and carries the application label and the HTTP metrics`() {
		val response = get("/actuator/prometheus")

		assertEquals(200, response.statusCode())
		assertTrue(response.body().contains("application=\"video-service\""))
		assertTrue(response.body().contains("http_server_requests_seconds_count"))
	}

	@Test
	fun `no other Actuator endpoint is reachable`() {
		for (path in listOf("/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info")) {
			assertNotEquals(200, get(path).statusCode(), path)
			assertNotEquals(200, get(path, token).statusCode(), "$path com token")
		}
	}
}
