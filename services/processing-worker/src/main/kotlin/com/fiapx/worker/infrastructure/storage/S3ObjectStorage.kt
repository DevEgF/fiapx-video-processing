package com.fiapx.worker.infrastructure.storage

import com.fiapx.worker.domain.ObjectStorage
import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.StoredObjectNotFoundException
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.core.sync.ResponseTransformer
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * [ObjectStorage] sobre o S3 (AWS SDK v2). O download vai direto para o disco, em fluxo (o vídeo pode ter 200 MB).
 * Toda falha do SDK ou de E/S local que não seja "chave inexistente" vira [StorageUnavailableException].
 */
class S3ObjectStorage(private val client: S3Client, private val bucket: String) : ObjectStorage {

	override fun download(key: String, target: Path) {
		try {
			client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build(), ResponseTransformer.toFile(target))
		} catch (_: NoSuchKeyException) {
			throw StoredObjectNotFoundException(key)
		} catch (failure: SdkException) {
			throw StorageUnavailableException(failure)
		} catch (failure: IOException) {
			throw StorageUnavailableException(failure)
		} catch (failure: UncheckedIOException) {
			throw StorageUnavailableException(failure)
		}
	}

	override fun upload(key: String, source: Path) {
		try {
			client.putObject(
				PutObjectRequest.builder().bucket(bucket).key(key).contentLength(Files.size(source)).build(),
				RequestBody.fromFile(source),
			)
		} catch (failure: SdkException) {
			throw StorageUnavailableException(failure)
		} catch (failure: IOException) {
			throw StorageUnavailableException(failure)
		}
	}
}
