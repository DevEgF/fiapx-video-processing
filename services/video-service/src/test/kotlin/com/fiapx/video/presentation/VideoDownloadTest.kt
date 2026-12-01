package com.fiapx.video.presentation

import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.Video
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.support.Eventually
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestHooks
import com.fiapx.video.support.TestJwt
import com.fiapx.video.support.TestVideos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `GET /videos/{id}/download` de ponta a ponta: HTTP, JWT, PostgreSQL e S3 reais. */
class VideoDownloadTest : IntegrationTest() {

	@Autowired
	private lateinit var repository: VideoRepository

	private val userId = UUID.randomUUID()
	private val token = TestJwt.token(userId, TestData.uniqueEmail("ana"))

	@BeforeEach
	@AfterEach
	fun resetHooks() = TestHooks.reset()

	private fun putZip(video: Video, bytes: ByteArray) {
		s3.putObject(PutObjectRequest.builder().bucket("fiapx-videos").key("outputs/${video.id}/frames.zip").build(), RequestBody.fromBytes(bytes))
	}

	/** Um vídeo do usuário do teste já concluído, com o zip no armazenamento. */
	private fun completedVideo(filename: String = "aula-01.mp4", bytes: ByteArray = TestData.randomBytes(5000)): Video {
		val video = TestVideos.video(ownerId = userId, filename = filename)
		repository.addQueued(video, TestVideos.uploaded(video))
		repository.applyTransition(video.id, StatusTransition.Completed("outputs/${video.id}/frames.zip", 3), Instant.now())
		putZip(video, bytes)
		return video
	}

	private fun error(response: HttpResponse<String>, status: Int, code: String) {
		assertEquals(status, response.statusCode(), response.body())
		assertEquals(code, bodyOf(response)["code"].stringValue())
	}

	@Test
	fun `the owner of a COMPLETED video downloads exactly the bytes of the zip with the headers of the contract`() {
		val bytes = TestData.randomBytes(20_000)
		val video = completedVideo(bytes = bytes)

		val response = getBytes("/videos/${video.id}/download", token)

		assertEquals(200, response.statusCode())
		assertEquals("application/zip", response.headers().firstValue("Content-Type").get())
		assertEquals("20000", response.headers().firstValue("Content-Length").get())
		assertEquals("attachment; filename=\"aula-01_frames.zip\"", response.headers().firstValue("Content-Disposition").get())
		assertContentEquals(bytes, response.body())
	}

	@Test
	fun `a user asking for the zip of someone else gets 404 with the very body of a video that does not exist`() {
		val video = completedVideo()
		val stranger = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail("bia"))

		val foreign = get("/videos/${video.id}/download", stranger)
		val missing = get("/videos/${UUID.randomUUID()}/download", stranger)

		error(foreign, 404, "VIDEO_NOT_FOUND")
		assertEquals(missing.body(), foreign.body())
		assertEquals(404, get("/videos/${video.id}", stranger).statusCode())
	}

	@Test
	fun `a video that does not exist is 404 VIDEO_NOT_FOUND`() {
		error(get("/videos/${UUID.randomUUID()}/download", token), 404, "VIDEO_NOT_FOUND")
	}

	@Test
	fun `a video that is not COMPLETED is 409 VIDEO_NOT_READY with its state`() {
		val queued = TestVideos.video(ownerId = userId).also { repository.addQueued(it, TestVideos.uploaded(it)) }
		val failed = TestVideos.video(ownerId = userId).also {
			repository.addQueued(it, TestVideos.uploaded(it))
			repository.applyTransition(it.id, StatusTransition.Failed("motivo"), Instant.now())
		}

		val queuedResponse = get("/videos/${queued.id}/download", token)
		val failedResponse = get("/videos/${failed.id}/download", token)

		error(queuedResponse, 409, "VIDEO_NOT_READY")
		assertTrue(bodyOf(queuedResponse)["message"].stringValue().contains("QUEUED"))
		error(failedResponse, 409, "VIDEO_NOT_READY")
		assertTrue(bodyOf(failedResponse)["message"].stringValue().contains("FAILED"))
	}

	@Test
	fun `without a token the download is 401`() {
		assertEquals(401, get("/videos/${UUID.randomUUID()}/download").statusCode())
	}

	@Test
	fun `a malicious file name cannot inject a header or break out of the quoted name`() {
		val video = completedVideo(filename = "a\"b\r\nX-Evil: 1.mp4")

		val response = getBytes("/videos/${video.id}/download", token)

		assertEquals(200, response.statusCode())
		assertNull(response.headers().firstValue("X-Evil").orElse(null))
		assertEquals("attachment; filename=\"abX-Evil: 1_frames.zip\"", response.headers().firstValue("Content-Disposition").get())
	}

	@Test
	fun `a non ASCII name has an ASCII fallback and the UTF-8 name in the encoded parameter`() {
		val video = completedVideo(filename = "Programação é ótimo.mp4")

		val disposition = getBytes("/videos/${video.id}/download", token).headers().firstValue("Content-Disposition").get()

		assertEquals(
			"attachment; filename=\"Programa__o _ _timo_frames.zip\"; filename*=UTF-8''Programa%C3%A7%C3%A3o%20%C3%A9%20%C3%B3timo_frames.zip",
			disposition,
		)
	}

	@Test
	fun `a name with nothing left after cleaning downloads as video_frames_zip`() {
		val video = completedVideo(filename = ".mp4")

		assertEquals(
			"attachment; filename=\"video_frames.zip\"",
			getBytes("/videos/${video.id}/download", token).headers().firstValue("Content-Disposition").get(),
		)
	}

	@Test
	fun `the storage stream is closed after a complete download`() {
		val video = completedVideo()

		getBytes("/videos/${video.id}/download", token)

		Eventually.await("o fluxo do armazenamento deveria estar fechado") { TestHooks.openedStreams.size == 1 && TestHooks.openedStreams.all { it.released } }
	}

	@Test
	fun `a client that gives up half way is an INFO without stack, the storage stream is closed and aborted, and the rest of the object is not read`() {
		val size = 80 * 1024 * 1024
		val video = completedVideo(bytes = TestData.randomBytes(size))
		val client = HttpClient.newHttpClient()
		val request = HttpRequest.newBuilder(uri("/videos/${video.id}/download")).header("Authorization", "Bearer $token").GET().build()

		val events = LogCapture.capturing(VideoController::class.java.name, RestExceptionHandler::class.java.name) { logs ->
			val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
			response.body().use { stream -> assertEquals(1024, stream.readNBytes(1024).size) }
			Eventually.await("o fluxo do armazenamento deveria ser fechado mesmo com o cliente desistindo") {
				TestHooks.openedStreams.size == 1 && TestHooks.openedStreams.all { it.released }
			}
			Eventually.await("a desistência deveria ser registrada") { logs.events.isNotEmpty() }
			logs.events
		}

		val stream = TestHooks.openedStreams.single()
		assertTrue(stream.aborted, "o fluxo do SDK deve ser abortado, não só fechado")
		Thread.sleep(1500)
		assertTrue(stream.bytesRead.get() < size / 2, "leu ${stream.bytesRead.get()} de $size bytes depois da desistência")
		assertEquals(listOf("INFO"), events.map { it.level.toString() })
		assertNull(events.single().throwableProxy)
	}

	private fun readUntilTheEnd(videoId: UUID): Pair<ByteArray, Throwable?> {
		val request = HttpRequest.newBuilder(uri("/videos/$videoId/download")).header("Authorization", "Bearer $token").GET().build()
		val received = java.io.ByteArrayOutputStream()
		val failure = java.util.concurrent.Executors.newSingleThreadExecutor().let { executor ->
			try {
				executor.submit<Throwable?> {
					try {
						HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream()).body().use { it.transferTo(received) }
						null
					} catch (failure: java.io.IOException) {
						failure
					}
				}.get(15, java.util.concurrent.TimeUnit.SECONDS)
			} finally {
				executor.shutdownNow()
			}
		}
		return received.toByteArray() to failure
	}

	private fun assertStorageFailureEndsTheConnection(failure: () -> Exception) {
		val bytes = TestData.randomBytes(2 * 1024 * 1024)
		val video = completedVideo(bytes = bytes)
		TestHooks.readFailure.set(300_000L to failure)

		val (received, error) = LogCapture.capturing(RestExceptionHandler::class.java.name, VideoController::class.java.name) { logs ->
			val outcome = readUntilTheEnd(video.id)
			Eventually.await("o erro deveria ser registrado") { logs.events.any { it.level.toString() == "ERROR" } }
			val errors = logs.events.filter { it.level.toString() == "ERROR" }
			assertEquals(1, errors.size, errors.toString())
			assertTrue(errors.single().formattedMessage.contains(video.id.toString()) || errors.single().throwableProxy.message.contains(video.id.toString()))
			assertNotNull(errors.single().throwableProxy, "o ERROR leva a pilha")
			outcome
		}

		assertNotNull(error, "o cliente deve ver a conexão encerrada, e não um corpo completo")
		assertTrue(received.size < bytes.size)
		assertContentEquals(bytes.copyOf(received.size), received, "só bytes do zip, nenhum JSON de erro no meio do corpo")
		Eventually.await("o fluxo deveria ser fechado") { TestHooks.openedStreams.all { it.released } }
		assertTrue(TestHooks.openedStreams.single().aborted)
	}

	@Test
	fun `an IOException from the storage in the middle of the download closes the connection and is logged as an error`() =
		assertStorageFailureEndsTheConnection { java.io.IOException("conexão com o armazenamento reiniciada") }

	@Test
	fun `a runtime failure of the SDK in the middle of the download closes the connection without writing an error body`() =
		assertStorageFailureEndsTheConnection { software.amazon.awssdk.core.exception.SdkClientException.create("checksum diferente") }

	@Test
	fun `HEAD answers the headers of the download without transferring the object`() {
		val video = completedVideo(bytes = TestData.randomBytes(30_000))
		val request = HttpRequest.newBuilder(uri("/videos/${video.id}/download")).header("Authorization", "Bearer $token")
			.method("HEAD", HttpRequest.BodyPublishers.noBody()).build()

		val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray())

		assertEquals(200, response.statusCode())
		assertEquals("30000", response.headers().firstValue("Content-Length").get())
		assertEquals("application/zip", response.headers().firstValue("Content-Type").get())
		assertEquals("attachment; filename=\"aula-01_frames.zip\"", response.headers().firstValue("Content-Disposition").get())
		assertEquals(0, response.body().size)
		Eventually.await("o fluxo deveria ser fechado") { TestHooks.openedStreams.size == 1 && TestHooks.openedStreams.all { it.released } }
		assertEquals(0, TestHooks.openedStreams.single().bytesRead.get(), "HEAD não lê o objeto")
		assertTrue(TestHooks.openedStreams.single().aborted)
	}

	@Test
	fun `a storage that is down is 503 STORAGE_UNAVAILABLE`() {
		val video = completedVideo()
		TestHooks.openFailure.set(StorageUnavailableException(IllegalStateException("fora")))

		val response = LogCapture.capturing(RestExceptionHandler::class.java.name) { get("/videos/${video.id}/download", token) }

		error(response, 503, "STORAGE_UNAVAILABLE")
	}

	@Test
	fun `a COMPLETED video whose zip is gone is 500 INTERNAL_ERROR, logged with the video id`() {
		val video = TestVideos.video(ownerId = userId).also {
			repository.addQueued(it, TestVideos.uploaded(it))
			repository.applyTransition(it.id, StatusTransition.Completed("outputs/${it.id}/frames.zip", 3), Instant.now())
		}

		val (response, events) = LogCapture.capturing(RestExceptionHandler::class.java.name) { logs ->
			get("/videos/${video.id}/download", token) to logs.events
		}

		error(response, 500, "INTERNAL_ERROR")
		assertTrue(events.single().throwableProxy.message.contains(video.id.toString()))
	}

	@Test
	fun `the video response carries the frame count and the error message once they exist`() {
		val completed = completedVideo()
		val failed = TestVideos.video(ownerId = userId).also {
			repository.addQueued(it, TestVideos.uploaded(it))
			repository.applyTransition(it.id, StatusTransition.Failed("O arquivo enviado não é um vídeo válido."), Instant.now())
		}

		val done = bodyOf(get("/videos/${completed.id}", token))
		val broken = bodyOf(get("/videos/${failed.id}", token))

		assertEquals("COMPLETED", done["status"].stringValue())
		assertEquals(3, done["frameCount"].asInt())
		assertTrue(done["errorMessage"].isNull)
		assertEquals("FAILED", broken["status"].stringValue())
		assertEquals("O arquivo enviado não é um vídeo válido.", broken["errorMessage"].stringValue())
		assertTrue(broken["frameCount"].isNull)
	}
}
