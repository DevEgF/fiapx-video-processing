package com.fiapx.video.bdd

import com.fiapx.video.support.Eventually
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestInfrastructure
import com.fiapx.video.support.TestJwt
import io.cucumber.java.pt.Dado
import io.cucumber.java.pt.E
import io.cucumber.java.pt.Entao
import io.cucumber.java.pt.Quando
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * Passos de `features/acompanhamento-de-video.feature`. O envio passa pela API HTTP real; os eventos do worker são
 * publicados no RabbitMQ real do contexto de teste, em `fiapx.video`, com as chaves de roteamento de verdade.
 */
class AcompanhamentoDeVideoSteps : IntegrationTest() {

	private lateinit var token: String
	private lateinit var userEmail: String
	private lateinit var videoId: String
	private val userId = UUID.randomUUID()
	private val zipBytes = TestData.randomBytes(4096)

	@Dado("um usuário autenticado que enviou o vídeo {string}")
	fun userWhoUploaded(filename: String) {
		userEmail = TestData.uniqueEmail("ana")
		token = TestJwt.token(userId, userEmail)
		val response = upload(token, filename, TestData.randomBytes(1024))
		assertEquals(202, response.statusCode(), response.body())
		videoId = bodyOf(response)["id"].stringValue()
	}

	@E("o resultado do processamento está guardado no armazenamento")
	fun resultIsStored() {
		s3.putObject(PutObjectRequest.builder().bucket("fiapx-videos").key("outputs/$videoId/frames.zip").build(), RequestBody.fromBytes(zipBytes))
	}

	@Quando("o worker publica o início e a conclusão do processamento com {int} quadros")
	fun workerStartsAndCompletes(frames: Int) {
		publish("video.processing.started", emptyMap())
		publish(
			"video.processing.completed",
			mapOf(
				"userId" to userId.toString(), "userEmail" to userEmail, "originalFilename" to "aula-01.mp4",
				"zipKey" to "outputs/$videoId/frames.zip", "frameCount" to frames, "zipSizeBytes" to zipBytes.size, "durationMs" to 1200,
			),
		)
	}

	@Quando("o worker publica a falha do processamento com o motivo {string}")
	fun workerFails(reason: String) {
		publish(
			"video.processing.failed",
			mapOf("userId" to userId.toString(), "userEmail" to userEmail, "originalFilename" to "falso.mp4", "reason" to reason),
		)
	}

	@Entao("o status do vídeo passa a ser {string}")
	fun statusBecomes(status: String) {
		Eventually.await("o vídeo deveria chegar a $status: ${get("/videos/$videoId", token).body()}") {
			bodyOf(get("/videos/$videoId", token))["status"].stringValue() == status
		}
	}

	@E("a consulta do vídeo mostra {int} quadros")
	fun showsFrames(frames: Int) {
		assertEquals(frames, bodyOf(get("/videos/$videoId", token))["frameCount"].asInt())
	}

	@E("a consulta do vídeo mostra o motivo {string}")
	fun showsReason(reason: String) {
		assertEquals(reason, bodyOf(get("/videos/$videoId", token))["errorMessage"].stringValue())
	}

	@E("o download devolve o zip do resultado com o nome {string}")
	fun downloadReturnsZip(filename: String) {
		val response = getBytes("/videos/$videoId/download", token)
		assertEquals(200, response.statusCode())
		assertEquals("application/zip", response.headers().firstValue("Content-Type").get())
		assertEquals("attachment; filename=\"$filename\"", response.headers().firstValue("Content-Disposition").get())
		assertContentEquals(zipBytes, response.body())
	}

	@E("o download responde {int} com o erro {string}")
	fun downloadRefused(status: Int, code: String) {
		val response = get("/videos/$videoId/download", token)
		assertEquals(status, response.statusCode(), response.body())
		assertEquals(code, bodyOf(response)["code"].stringValue())
	}

	private fun publish(routingKey: String, extra: Map<String, Any>) {
		val event = mapOf(
			"eventId" to UUID.randomUUID().toString(), "occurredAt" to "2026-11-23T14:05:14.102Z", "videoId" to videoId,
		) + extra
		check(TestInfrastructure.rabbit.publish("fiapx.video", routingKey, json.writeValueAsString(event)))
	}
}
