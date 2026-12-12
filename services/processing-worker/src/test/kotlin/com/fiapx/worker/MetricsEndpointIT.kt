package com.fiapx.worker

import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.VideoUploaded
import com.fiapx.worker.support.IntegrationTest
import com.fiapx.worker.support.TestInfrastructure
import com.fiapx.worker.support.TestVideos
import com.fiapx.worker.support.WorkerHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.web.server.LocalServerPort
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** `/actuator/prometheus` do worker, lido por HTTP depois de o fluxo real (broker, S3, ffmpeg) processar vídeos. */
class MetricsEndpointIT : IntegrationTest() {

	@LocalServerPort
	private var port: Int = 0

	@Autowired
	private lateinit var hooks: WorkerHooks

	private val rabbit get() = TestInfrastructure.rabbit
	private val http: HttpClient = HttpClient.newHttpClient()

	@BeforeEach
	fun cleanState() {
		hooks.reset()
		listOf(PROCESS, DLQ, STATUS, NOTIFICATION).forEach { rabbit.purge(it) }
	}

	@AfterEach
	fun resetHooks() = hooks.reset()

	private fun get(path: String): HttpResponse<String> =
		http.send(HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET().build(), HttpResponse.BodyHandlers.ofString())

	/** Valor da série que começa com [prefix] no texto do Prometheus, ou null se não existe. */
	private fun scrape(prefix: String): Double? {
		val response = get("/actuator/prometheus")
		assertEquals(200, response.statusCode())
		return response.body().lineSequence().firstOrNull { it.startsWith(prefix) }?.substringAfterLast(' ')?.toDouble()
	}

	private fun processed(result: String) = scrape("fiapx_videos_processed_total{application=\"processing-worker\",result=\"$result\"}")

	private fun timerCount() = scrape("fiapx_video_processing_seconds_count{application=\"processing-worker\"")

	/** O contador sobe depois da publicação do evento: espera a condição por até 30 s. */
	private fun eventually(message: String, condition: () -> Boolean) {
		val deadline = System.currentTimeMillis() + 30_000
		while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(100)
		check(condition()) { message }
	}

	private fun givenVideo(content: ByteArray, filename: String): VideoUploaded {
		val event = TestVideos.uploaded(filename = filename)
		s3.putObject(PutObjectRequest.builder().bucket(TestInfrastructure.BUCKET).key(event.storageKey).build(), RequestBody.fromBytes(content))
		return event
	}

	private fun publish(event: VideoUploaded) = rabbit.publish("video.uploaded", TestVideos.uploadedJson(event), event.eventId.toString())

	@Test
	fun `every result exists from startup and the timer has a histogram`() {
		for (result in listOf("completed", "failed", "retry")) {
			assertTrue((processed(result) ?: -1.0) >= 0.0, "série result=$result ausente")
		}
		assertTrue(get("/actuator/prometheus").body().contains("fiapx_video_processing_seconds_bucket"), "histograma ausente")
	}

	@Test
	fun `a processed video counts as completed and is timed`() {
		val completedBefore = processed("completed")!!
		val timedBefore = timerCount() ?: 0.0

		publish(givenVideo(TestVideos.sampleBytes(3), "aula.mp4"))
		rabbit.awaitMessages(STATUS, 2)

		eventually("o vídeo não foi contado como concluído") { processed("completed") == completedBefore + 1 }
		assertEquals(timedBefore + 1, timerCount())
	}

	@Test
	fun `a text file named like a video counts as failed`() {
		val failedBefore = processed("failed")!!

		publish(givenVideo("isto não é um vídeo\n".repeat(100).toByteArray(), "falso.mp4"))
		rabbit.awaitMessages(NOTIFICATION, 1)

		eventually("a falha definitiva não foi contada") { processed("failed") == failedBefore + 1 }
	}

	@Test
	fun `a failure that is given back to the queue counts as retry on every delivery`() {
		val retryBefore = processed("retry")!!
		val event = givenVideo(TestVideos.sampleBytes(3), "aula.mp4")
		hooks.downloadFailure = { StorageUnavailableException(java.io.IOException("armazenamento fora do ar")) }

		publish(event)
		rabbit.awaitMessages(DLQ, 1)

		assertEquals(retryBefore + 3, processed("retry"))
	}

	@Test
	fun `only health and prometheus are exposed`() {
		assertEquals(200, get("/actuator/prometheus").statusCode())
		for (path in listOf("/actuator/env", "/actuator/beans", "/actuator/metrics", "/actuator/info")) {
			assertNotEquals(200, get(path).statusCode(), path)
		}
	}

	private companion object {
		const val PROCESS = "video.process"
		const val DLQ = "video.process.dlq"
		const val STATUS = "video.status"
		const val NOTIFICATION = "video.notification"
	}
}
