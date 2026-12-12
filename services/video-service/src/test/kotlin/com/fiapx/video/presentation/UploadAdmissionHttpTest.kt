package com.fiapx.video.presentation

import com.fiapx.video.application.UploadAdmission
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestJwt
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import java.net.http.HttpResponse
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** O filtro de admissão do envio, pela API HTTP real: decide pelo Content-Length, antes de o corpo ser lido. */
class UploadAdmissionHttpTest : IntegrationTest() {

	@Autowired
	private lateinit var admission: UploadAdmission

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val token = TestJwt.token()

	private fun objectCount() = s3.listObjectsV2(ListObjectsV2Request.builder().bucket("fiapx-videos").prefix("uploads/").build()).keyCount()

	private fun videoCount() = jdbc.sql("SELECT count(*) FROM videos").query(Int::class.java).single()

	private fun assertError(response: HttpResponse<String>, status: Int, code: String) {
		assertEquals(status, response.statusCode(), response.body())
		val body = bodyOf(response)
		assertEquals(setOf("code", "message"), body.propertyNames().toSet())
		assertEquals(code, body["code"].stringValue())
		assertTrue(body["message"].stringValue().isNotBlank())
	}

	@Test
	fun `with the budget taken the upload is 503 UPLOAD_CAPACITY_EXCEEDED with Retry-After, and nothing is stored or recorded`() {
		val objects = objectCount()
		val videos = videoCount()
		assertTrue(admission.tryReserve(admission.capacityBytes))
		val response = try {
			upload(token, "aula.mp4", ByteArray(1024) { 1 })
		} finally {
			admission.release(admission.capacityBytes)
		}

		assertError(response, 503, "UPLOAD_CAPACITY_EXCEEDED")
		assertEquals("5", response.headers().firstValue("Retry-After").orElse(null))
		assertEquals(objects, objectCount())
		assertEquals(videos, videoCount())
		assertEquals(0, admission.inFlightBytes)
		assertEquals(202, upload(token, "aula.mp4", ByteArray(1024) { 1 }).statusCode(), "com o orçamento de volta o envio passa")
	}

	@Test
	fun `an upload without Content-Length is 411 LENGTH_REQUIRED`() {
		val response = uploadChunked(token, "aula.mp4", ByteArray(1024) { 1 })

		assertError(response, 411, "LENGTH_REQUIRED")
		assertEquals(0, admission.inFlightBytes)
	}

	@Test
	fun `a declared length above the request limit is 413 FILE_TOO_LARGE without storing anything`() {
		val objects = objectCount()

		val response = upload(token, "enorme.mp4", ByteArray(1_300_000) { 1 })

		assertError(response, 413, "FILE_TOO_LARGE")
		assertEquals(objects, objectCount())
		assertEquals(0, admission.inFlightBytes)
	}

	@Test
	fun `the reservation is back to zero after a successful upload and after rejected ones`() {
		assertEquals(202, upload(token, "ok.mp4", ByteArray(2048) { 1 }).statusCode())
		assertEquals(0, admission.inFlightBytes)
		assertEquals(400, upload(token, "notas.txt", ByteArray(2048) { 1 }).statusCode())
		assertEquals(0, admission.inFlightBytes)
		assertEquals(413, upload(token, "grande.mp4", ByteArray(70 * 1024) { 1 }).statusCode())
		assertEquals(0, admission.inFlightBytes)
	}

	@Test
	fun `an unauthenticated upload is 401 and reserves nothing, even with the budget taken`() {
		assertTrue(admission.tryReserve(admission.capacityBytes))
		try {
			assertError(upload(null, "aula.mp4", ByteArray(1024) { 1 }), 401, "UNAUTHORIZED")
			assertError(upload("isto.nao.e.jwt", "aula.mp4", ByteArray(1024) { 1 }), 401, "UNAUTHORIZED")
			assertEquals(admission.capacityBytes, admission.inFlightBytes)
		} finally {
			admission.release(admission.capacityBytes)
		}
		assertEquals(0, admission.inFlightBytes)
	}

	@Test
	fun `other routes are not subject to admission even with the budget taken`() {
		assertTrue(admission.tryReserve(admission.capacityBytes))
		try {
			assertEquals(200, get("/videos", token).statusCode())
		} finally {
			admission.release(admission.capacityBytes)
		}
	}
}
