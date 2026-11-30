package com.fiapx.video.infrastructure.storage

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.S3Configuration
import java.net.URI

/** Monta o cliente do AWS SDK para o servidor S3 do cluster (SeaweedFS). */
object S3Clients {

	fun create(properties: StorageProperties): S3Client {
		require(properties.accessKey.isNotBlank() && properties.secretKey.isNotBlank()) {
			"app.storage.access-key e app.storage.secret-key são obrigatórias (variáveis APP_STORAGE_ACCESS_KEY e APP_STORAGE_SECRET_KEY)"
		}
		return S3Client.builder()
			.endpointOverride(URI.create(properties.endpoint))
			.region(Region.of(properties.region))
			.credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(properties.accessKey, properties.secretKey)))
			// Sem DNS por bucket: o servidor é acessado por caminho (http://storage:8333/fiapx-videos/...).
			.serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
			.build()
	}
}
