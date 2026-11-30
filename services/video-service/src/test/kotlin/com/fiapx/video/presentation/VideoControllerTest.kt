package com.fiapx.video.presentation

import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestJwt
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler
import java.time.Instant
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A API de vídeos de ponta a ponta: HTTP real, JWT real, PostgreSQL, RabbitMQ e S3 reais. */
class VideoControllerTest : IntegrationTest() {

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val userId = UUID.randomUUID()
	private val email = TestData.uniqueEmail("ana")
	private val token = TestJwt.token(userId, email)

	private fun objectCount(): Int =
		s3.listObjectsV2(ListObjectsV2Request.builder().bucket("fiapx-videos").prefix("uploads/").build()).keyCount()

	@Test
	fun `a valid upload answers 202 with the QUEUED video, stores the object and records the outbox event`() {
		val content = TestData.randomBytes(2048)

		val response = upload(token, "aula-01.mp4", content)

		assertEquals(202, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals(
			setOf("id", "originalFilename", "sizeBytes", "status", "frameCount", "errorMessage", "createdAt", "updatedAt"),
			body.propertyNames().toSet(),
		)
		assertEquals("QUEUED", body["status"].stringValue())
		assertEquals("aula-01.mp4", body["originalFilename"].stringValue())
		assertEquals(2048L, body["sizeBytes"].asLong())
		assertTrue(body["frameCount"].isNull)
		assertTrue(body["errorMessage"].isNull)
		assertTrue(Instant.parse(body["createdAt"].stringValue()) <= Instant.now())
		val id = UUID.fromString(body["id"].stringValue())
		val stored = s3.getObjectAsBytes(GetObjectRequest.builder().bucket("fiapx-videos").key("uploads/$id/source.mp4").build())
		assertContentEquals(content, stored.asByteArray())
		val row = jdbc.sql("SELECT user_id, user_email, status, storage_key FROM videos WHERE id = ?").param(id)
			.query { rs, _ -> listOf(rs.getObject("user_id"), rs.getString("user_email"), rs.getString("status"), rs.getString("storage_key")) }
			.single()
		assertEquals(listOf<Any>(userId, email, "QUEUED", "uploads/$id/source.mp4"), row)
		val event = jdbc.sql("SELECT routing_key, payload::text FROM outbox WHERE payload ->> 'videoId' = ? AND published_at IS NULL")
			.param(id.toString()).query { rs, _ -> rs.getString(1) to rs.getString(2) }.single()
		assertEquals("video.uploaded", event.first)
		assertEquals(email, json.readTree(event.second)["userEmail"].stringValue())
	}

	@Test
	fun `a txt file is 400 UNSUPPORTED_FORMAT and nothing is stored`() {
		val before = objectCount()

		val response = upload(token, "notas.txt", "texto".toByteArray())

		assertError(response, 400, "UNSUPPORTED_FORMAT")
		assertEquals(before, objectCount())
	}

	@Test
	fun `an empty file is 400 EMPTY_FILE`() {
		assertError(upload(token, "vazio.mp4", ByteArray(0)), 400, "EMPTY_FILE")
	}

	@Test
	fun `a file above the limit is 413 FILE_TOO_LARGE and nothing is stored`() {
		val before = objectCount()

		val response = upload(token, "grande.mp4", ByteArray(70 * 1024) { 1 })

		assertError(response, 413, "FILE_TOO_LARGE")
		assertEquals(before, objectCount())
	}

	@Test
	fun `a file of exactly the limit is accepted, even with the multipart overhead, and one byte more is 413`() {
		// O limite configurado nos testes é 64KB (IntegrationTest).
		val limit = 64 * 1024

		assertEquals(202, upload(token, "limite.mp4", ByteArray(limit) { 1 }).statusCode())
		assertError(upload(token, "acima.mp4", ByteArray(limit + 1) { 1 }), 413, "FILE_TOO_LARGE")
	}

	@Test
	fun `a request without the file part is 400 VALIDATION_ERROR`() {
		assertError(upload(token, "aula.mp4", byteArrayOf(1), partName = "outro"), 400, "VALIDATION_ERROR")
	}

	@Test
	fun `a request that is not multipart is 415 with the error body`() {
		val response = postText("/videos", "texto", token)

		assertError(response, 415, "UNSUPPORTED_MEDIA_TYPE")
	}

	@Test
	fun `a path traversal filename is stored as plain data and the object key has only the id`() {
		val response = upload(token, "../../etc/passwd.mp4", byteArrayOf(1, 2, 3))

		assertEquals(202, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals("passwd.mp4", body["originalFilename"].stringValue())
		val id = body["id"].stringValue()
		val keys = s3.listObjectsV2(ListObjectsV2Request.builder().bucket("fiapx-videos").prefix("uploads/$id").build()).contents().map { it.key() }
		assertEquals(listOf("uploads/$id/source.mp4"), keys)
	}

	@Test
	fun `without a token or with an expired token the upload is 401 and nothing is stored`() {
		val before = objectCount()

		assertEquals(401, upload(null, "aula.mp4", byteArrayOf(1)).statusCode())
		assertEquals(401, upload(TestJwt.expiredToken(), "aula.mp4", byteArrayOf(1)).statusCode())

		assertEquals(before, objectCount())
	}

	@Test
	fun `when the database rejects the record the answer is 500, the stored object is removed and no outbox row remains`() {
		// O e-mail do token passa pela validação do JWT, mas não cabe na coluna user_email (254).
		val longEmail = "a".repeat(300) + "@fiapx.test"
		val objectsBefore = objectCount()
		val outboxBefore = jdbc.sql("SELECT count(*) FROM outbox").query(Int::class.java).single()

		val response = LogCapture.capturing("com.fiapx.video.presentation.RestExceptionHandler") { logs ->
			val result = upload(TestJwt.token(email = longEmail), "aula.mp4", byteArrayOf(1, 2, 3))
			assertEquals(1, logs.events.size)
			result
		}

		assertError(response, 500, "INTERNAL_ERROR")
		assertEquals(objectsBefore, objectCount(), "o objeto gravado deve ser apagado")
		assertEquals(outboxBefore, jdbc.sql("SELECT count(*) FROM outbox").query(Int::class.java).single())
	}

	@Test
	fun `the list shows the uploaded video as QUEUED, only the videos of the caller, newest first`() {
		val ana = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail("ana"))
		val bruno = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail("bruno"))
		val first = bodyOf(upload(ana, "um.mp4", byteArrayOf(1)))["id"].stringValue()
		Thread.sleep(5)
		val second = bodyOf(upload(ana, "dois.avi", byteArrayOf(2)))["id"].stringValue()
		upload(bruno, "do-bruno.mkv", byteArrayOf(3))

		val body = bodyOf(get("/videos", ana))

		assertEquals(setOf("items", "page", "size", "total"), body.propertyNames().toSet())
		assertEquals(listOf(second, first), body["items"].toList().map { it["id"].stringValue() })
		assertTrue(body["items"].toList().all { it["status"].stringValue() == "QUEUED" })
		assertEquals(0, body["page"].asInt())
		assertEquals(20, body["size"].asInt())
		assertEquals(2L, body["total"].asLong())
	}

	@Test
	fun `the list filters by status, paginates and limits size to 100`() {
		val caller = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail())
		val ids = (1..3).map { bodyOf(upload(caller, "v$it.mp4", byteArrayOf(1)))["id"].stringValue() }
		jdbc.sql("UPDATE videos SET status = 'COMPLETED' WHERE id = ?").param(UUID.fromString(ids[0])).update()

		assertEquals(listOf(ids[0]), bodyOf(get("/videos?status=COMPLETED", caller))["items"].toList().map { it["id"].stringValue() })
		assertEquals(2L, bodyOf(get("/videos?status=QUEUED", caller))["total"].asLong())
		val page = bodyOf(get("/videos?page=1&size=2", caller))
		assertEquals(1, page["items"].size())
		assertEquals(3L, page["total"].asLong())
		assertEquals(100, bodyOf(get("/videos?size=1000", caller))["size"].asInt())
	}

	@Test
	fun `invalid list parameters are 400 VALIDATION_ERROR`() {
		for (query in listOf("status=PENDING", "status=queued", "page=-1", "size=0", "size=-5", "page=abc")) {
			assertError(get("/videos?$query", token), 400, "VALIDATION_ERROR")
		}
	}

	@Test
	fun `get by id returns the video of the caller`() {
		val id = bodyOf(upload(token, "aula.mp4", byteArrayOf(1)))["id"].stringValue()

		val response = get("/videos/$id", token)

		assertEquals(200, response.statusCode())
		assertEquals(id, bodyOf(response)["id"].stringValue())
		assertEquals("QUEUED", bodyOf(response)["status"].stringValue())
	}

	@Test
	fun `get by id of another user is 404 VIDEO_NOT_FOUND, with the same body as an unknown id`() {
		val owner = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail())
		val intruder = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail())
		val id = bodyOf(upload(owner, "aula.mp4", byteArrayOf(1)))["id"].stringValue()

		val foreign = get("/videos/$id", intruder)
		val unknown = get("/videos/${UUID.randomUUID()}", intruder)

		assertError(foreign, 404, "VIDEO_NOT_FOUND")
		assertEquals(foreign.body(), unknown.body())
		assertEquals(404, unknown.statusCode())
		assertNotEquals(404, get("/videos/$id", owner).statusCode())
	}

	@Test
	fun `get by an id that is not a UUID is 400 VALIDATION_ERROR`() {
		assertError(get("/videos/nao-e-uuid", token), 400, "VALIDATION_ERROR")
	}

	@Test
	fun `a wrong method on a video route is 405 and an unknown sub path is 404, both with the error body`() {
		val wrongMethod = LogCapture.capturing(ResponseEntityExceptionHandler.PAGE_NOT_FOUND_LOG_CATEGORY) { delete("/videos", token) }
		assertError(wrongMethod, 405, "METHOD_NOT_ALLOWED")
		assertError(get("/videos/${UUID.randomUUID()}/nada/mais", token), 404, "NOT_FOUND")
	}

	private fun assertError(response: java.net.http.HttpResponse<String>, status: Int, code: String) {
		assertEquals(status, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals(setOf("code", "message"), body.propertyNames().toSet())
		assertEquals(code, body["code"].stringValue())
		assertTrue(body["message"].stringValue().isNotBlank())
	}
}
