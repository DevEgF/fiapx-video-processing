package com.fiapx.video.infrastructure

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize

/**
 * Propriedades `app.upload.*`.
 * - [maxSize]: limite por arquivo; vale para o caso de uso e para o multipart do Spring.
 * - [maxInFlightBytes]: orçamento de bytes de envios em andamento por réplica (ver `UploadAdmission`). O multipart grava
 *   cada arquivo inteiro em `/tmp` antes do controller, então este orçamento precisa caber no `emptyDir` de `/tmp`
 *   do Deployment (1Gi).
 */
@ConfigurationProperties("app.upload")
data class UploadProperties(
	val maxSize: DataSize = DataSize.ofMegabytes(200),
	val maxInFlightBytes: DataSize = DataSize.ofMegabytes(800),
) {
	/** Maior corpo de requisição aceito: o arquivo no limite mais a sobra do multipart (fronteiras e cabeçalhos). */
	fun maxRequestBytes(): Long = maxSize.toBytes() + MULTIPART_MARGIN_BYTES

	private companion object {
		const val MULTIPART_MARGIN_BYTES = 1024L * 1024L
	}
}
