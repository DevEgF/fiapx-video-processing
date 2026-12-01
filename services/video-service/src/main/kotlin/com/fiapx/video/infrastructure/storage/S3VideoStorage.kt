package com.fiapx.video.infrastructure.storage

import com.fiapx.video.domain.StorageUnavailableException
import com.fiapx.video.domain.StoredObject
import com.fiapx.video.domain.StoredObjectNotFoundException
import com.fiapx.video.domain.VideoStorage
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.NoSuchKeyException
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import java.io.InputStream

/** [VideoStorage] sobre o S3 (AWS SDK v2). Toda falha do SDK que não seja "chave inexistente" vira [StorageUnavailableException]. */
class S3VideoStorage(private val client: S3Client, private val bucket: String) : VideoStorage {

	override fun store(key: String, content: InputStream, sizeBytes: Long) {
		try {
			client.putObject(
				PutObjectRequest.builder().bucket(bucket).key(key).contentLength(sizeBytes).build(),
				RequestBody.fromInputStream(content, sizeBytes),
			)
		} catch (failure: SdkException) {
			throw StorageUnavailableException(failure)
		}
	}

	override fun open(key: String): StoredObject {
		try {
			val response = client.getObject(GetObjectRequest.builder().bucket(bucket).key(key).build())
			return StoredObject(response, response.response().contentLength()) { response.abort() }
		} catch (_: NoSuchKeyException) {
			throw StoredObjectNotFoundException(key)
		} catch (failure: SdkException) {
			throw StorageUnavailableException(failure)
		}
	}

	override fun delete(key: String) {
		try {
			client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(key).build())
		} catch (failure: SdkException) {
			throw StorageUnavailableException(failure)
		}
	}
}
