package com.fiapx.worker.infrastructure.storage

import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.StoredObjectNotFoundException
import com.fiapx.worker.support.TestData
import com.fiapx.worker.support.TestInfrastructure
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import software.amazon.awssdk.services.s3.S3Client
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** O adaptador contra o servidor S3 de verdade (SeaweedFS, a imagem do cluster). */
class S3ObjectStorageIT {

	@TempDir
	lateinit var dir: Path

	private val storage = S3ObjectStorage(client, TestInfrastructure.BUCKET)

	@Test
	fun `what is uploaded can be downloaded byte for byte`() {
		val key = "outputs/${UUID.randomUUID()}/frames.zip"
		val content = TestData.randomBytes(300_000)
		val source = Files.write(dir.resolve("origem.bin"), content)

		storage.upload(key, source)
		val target = dir.resolve("destino.bin")
		storage.download(key, target)

		assertContentEquals(content, Files.readAllBytes(target))
	}

	@Test
	fun `uploading the same key again overwrites it`() {
		val key = "outputs/${UUID.randomUUID()}/frames.zip"

		storage.upload(key, Files.writeString(dir.resolve("a.bin"), "primeiro"))
		storage.upload(key, Files.writeString(dir.resolve("b.bin"), "segundo"))
		val target = dir.resolve("destino.bin")
		storage.download(key, target)

		assertEquals("segundo", Files.readString(target))
	}

	@Test
	fun `a missing key is a not-found error, not a storage failure`() {
		assertThrows<StoredObjectNotFoundException> { storage.download("uploads/${UUID.randomUUID()}/source.mp4", dir.resolve("x.bin")) }
	}

	@Test
	fun `an unreachable server is a storage failure`() {
		val unreachable = S3Clients.create(TestInfrastructure.storageProperties().copy(endpoint = "http://127.0.0.1:1"))
		val broken = S3ObjectStorage(unreachable, TestInfrastructure.BUCKET)

		assertThrows<StorageUnavailableException> { broken.download("qualquer", dir.resolve("x.bin")) }
		assertThrows<StorageUnavailableException> { broken.upload("qualquer", Files.writeString(dir.resolve("y.bin"), "y")) }
		unreachable.close()
	}

	@Test
	fun `a failure writing the local file is a storage failure`() {
		val key = "outputs/${UUID.randomUUID()}/frames.zip"
		storage.upload(key, Files.writeString(dir.resolve("a.bin"), "conteúdo"))

		assertThrows<StorageUnavailableException> { storage.download(key, dir.resolve("sem-pasta/destino.bin")) }
	}

	@Test
	fun `the client refuses to be built without credentials`() {
		assertThrows<IllegalArgumentException> { S3Clients.create(StorageProperties()) }
	}

	private companion object {
		lateinit var client: S3Client

		@JvmStatic
		@BeforeAll
		fun bucket() {
			client = S3Clients.create(TestInfrastructure.storageProperties())
			TestInfrastructure.ensureBucket(client)
		}
	}
}
