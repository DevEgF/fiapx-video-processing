package com.fiapx.video.domain

import java.io.InputStream

/**
 * Objeto lido do armazenamento. Quem abre fecha: o fluxo vem direto da rede. Se a leitura não vai até o fim (o cliente
 * desistiu, o armazenamento falhou), use [abort] em vez de [close]: fechar um fluxo de rede não lido até o fim pode
 * consumir o resto do objeto para reaproveitar a conexão; abortar descarta a conexão sem ler mais nada.
 */
data class StoredObject(val stream: InputStream, val sizeBytes: Long, private val abortAction: (() -> Unit)? = null) : AutoCloseable {
	override fun close() = stream.close()

	/** Descarta o fluxo sem ler o que falta. */
	fun abort() = (abortAction ?: ::close)()
}

/** Porta do armazenamento de objetos (S3). As chaves seguem `uploads/{videoId}/source.{ext}`. */
interface VideoStorage {

	/** Grava o objeto em fluxo, sem carregá-lo na memória; [sizeBytes] é o tamanho exato do conteúdo. */
	fun store(key: String, content: InputStream, sizeBytes: Long)

	/** Abre o objeto para leitura; [StoredObjectNotFoundException] se a chave não existe. */
	fun open(key: String): StoredObject

	/** Apaga o objeto; chave inexistente não é erro. */
	fun delete(key: String)
}
