package com.fiapx.video.support

import org.testcontainers.postgresql.PostgreSQLContainer
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException
import software.amazon.awssdk.services.s3.model.CreateBucketRequest
import software.amazon.awssdk.core.exception.SdkException

/**
 * Contêineres compartilhados por toda a JVM de teste: cada um sobe na primeira vez que alguém o usa
 * e vale para todas as classes (os testes de integração, o BDD e os ITs de adaptador). Nenhum teste
 * sobe um conjunto próprio.
 */
object TestInfrastructure {

	/** Bucket criado nos testes (o do cluster tem o mesmo nome). */
	const val BUCKET = "fiapx-videos"

	val postgres: PostgreSQLContainer by lazy { PostgreSQLContainer("postgres:17.9-alpine").apply { start() } }

	val rabbit: RabbitContainer by lazy {
		RabbitContainer().apply {
			start()
			importDefinitions()
		}
	}

	val storage: SeaweedFsContainer by lazy { SeaweedFsContainer().apply { start() } }

	/**
	 * Cria o bucket, com repetição: a porta S3 abre uns segundos antes de o filer aceitar a criação.
	 * Quem chama passa o cliente que quer exercitar.
	 */
	fun ensureBucket(client: S3Client, bucket: String = BUCKET) {
		val deadline = System.nanoTime() + 60_000_000_000L
		while (true) {
			try {
				client.createBucket(CreateBucketRequest.builder().bucket(bucket).build())
				return
			} catch (_: BucketAlreadyOwnedByYouException) {
				return
			} catch (failure: SdkException) {
				if (System.nanoTime() > deadline) throw failure
				Thread.sleep(500)
			}
		}
	}
}
