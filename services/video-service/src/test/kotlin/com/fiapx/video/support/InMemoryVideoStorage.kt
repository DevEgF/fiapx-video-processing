package com.fiapx.video.support

import com.fiapx.video.domain.StoredObject
import com.fiapx.video.domain.StoredObjectNotFoundException
import com.fiapx.video.domain.VideoStorage
import java.io.ByteArrayInputStream
import java.io.InputStream

/** Armazenamento em memória só para os testes de unidade do caso de uso (o adaptador real tem o seu IT). */
class InMemoryVideoStorage : VideoStorage {

	val objects = linkedMapOf<String, ByteArray>()
	val deleted = mutableListOf<String>()
	var failOnStore: RuntimeException? = null
	var failOnDelete: RuntimeException? = null
	var failOnOpen: RuntimeException? = null
	val opened = mutableListOf<String>()

	override fun store(key: String, content: InputStream, sizeBytes: Long) {
		failOnStore?.let { throw it }
		objects[key] = content.readAllBytes()
	}

	override fun open(key: String): StoredObject {
		failOnOpen?.let { throw it }
		opened += key
		val bytes = objects[key] ?: throw StoredObjectNotFoundException(key)
		return StoredObject(ByteArrayInputStream(bytes), bytes.size.toLong())
	}

	override fun delete(key: String) {
		deleted += key
		failOnDelete?.let { throw it }
		objects.remove(key)
	}
}
