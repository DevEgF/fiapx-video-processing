package com.fiapx.worker.infrastructure.storage

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Propriedades `app.storage.*`. As credenciais chegam só por variável de ambiente
 * (`APP_STORAGE_ACCESS_KEY` e `APP_STORAGE_SECRET_KEY`, do Secret `storage-credentials`); nenhum
 * arquivo versionado leva valor para elas.
 */
@ConfigurationProperties("app.storage")
data class StorageProperties(
	val endpoint: String = "http://storage:8333",
	val region: String = "us-east-1",
	val bucket: String = "fiapx-videos",
	val accessKey: String = "",
	val secretKey: String = "",
)
