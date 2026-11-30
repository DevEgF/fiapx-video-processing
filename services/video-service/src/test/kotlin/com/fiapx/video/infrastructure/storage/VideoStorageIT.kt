package com.fiapx.video.infrastructure.storage

import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.StoredObjectNotFoundException
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestInfrastructure
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.HeadObjectRequest
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * O cliente do AWS SDK contra o servidor S3 real do cluster (SeaweedFS), sem dublê. É o primeiro
 * encontro dos dois: se o SDK exigisse algo que o servidor não entende, falharia aqui.
 */
class VideoStorageIT {

	private val storage = S3VideoStorage(client, TestInfrastructure.BUCKET)

	@Test
	fun `store then open returns the same bytes and the same size for a small object`() {
		val key = newKey()
		val content = "conteúdo pequeno".toByteArray()

		storage.store(key, ByteArrayInputStream(content), content.size.toLong())

		storage.open(key).use { stored ->
			assertEquals(content.size.toLong(), stored.sizeBytes)
			assertContentEquals(content, stored.stream.readAllBytes())
		}
	}

	@Test
	fun `store then open returns the same bytes for an object of several megabytes streamed without a known mark`() {
		val key = newKey()
		val content = TestData.randomBytes(6 * 1024 * 1024 + 123)

		// Um fluxo que não aceita mark/reset, como o de um arquivo recebido pelo multipart.
		storage.store(key, NoMarkInputStream(ByteArrayInputStream(content)), content.size.toLong())

		storage.open(key).use { stored ->
			assertEquals(content.size.toLong(), stored.sizeBytes)
			assertContentEquals(content, stored.stream.readAllBytes())
		}
	}

	@Test
	fun `opening a key that does not exist throws the domain exception`() {
		assertFailsWith<StoredObjectNotFoundException> { storage.open(newKey()) }
	}

	@Test
	fun `delete removes the object and tolerates a key that does not exist`() {
		val key = newKey()
		storage.store(key, ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)

		storage.delete(key)
		storage.delete(newKey())

		assertFailsWith<StoredObjectNotFoundException> { storage.open(key) }
	}

	@Test
	fun `a failure to reach the server becomes StorageUnavailableException`() {
		val unreachable = S3VideoStorage(
			S3Clients.create(
				StorageProperties(
					endpoint = "http://localhost:1",
					accessKey = TestInfrastructure.storage.accessKey,
					secretKey = TestInfrastructure.storage.secretKey,
					bucket = TestInfrastructure.BUCKET,
				),
			),
			TestInfrastructure.BUCKET,
		)

		LogCapture.capturing("software.amazon.awssdk") {
			assertThrows<StorageUnavailableException> { unreachable.store(newKey(), ByteArrayInputStream(byteArrayOf(1)), 1) }
			assertThrows<StorageUnavailableException> { unreachable.open(newKey()) }
		}
	}

	@Test
	fun `the stored object is visible to a plain head request with the right size`() {
		val key = newKey()
		storage.store(key, ByteArrayInputStream(ByteArray(10)), 10)

		val head = client.headObject(HeadObjectRequest.builder().bucket(TestInfrastructure.BUCKET).key(key).build())

		assertEquals(10L, head.contentLength())
	}

	private fun newKey() = "uploads/${UUID.randomUUID()}/source.mp4"

	/** Fluxo sem suporte a mark/reset: o SDK não pode contar com reler o corpo. */
	private class NoMarkInputStream(private val delegate: InputStream) : InputStream() {
		override fun read(): Int = delegate.read()
		override fun read(b: ByteArray, off: Int, len: Int): Int = delegate.read(b, off, len)
		override fun markSupported(): Boolean = false
	}

	companion object {
		private val properties by lazy {
			StorageProperties(
				endpoint = TestInfrastructure.storage.endpoint,
				accessKey = TestInfrastructure.storage.accessKey,
				secretKey = TestInfrastructure.storage.secretKey,
				bucket = TestInfrastructure.BUCKET,
			)
		}
		private val client: S3Client by lazy { S3Clients.create(properties) }

		@BeforeAll
		@JvmStatic
		fun createBucket() = TestInfrastructure.ensureBucket(client)
	}
}
