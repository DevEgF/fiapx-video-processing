package com.fiapx.video.infrastructure

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize

/** Propriedades `app.upload.*`. [maxSize] é o limite por arquivo e vale também para o multipart do Spring. */
@ConfigurationProperties("app.upload")
data class UploadProperties(val maxSize: DataSize = DataSize.ofMegabytes(200))
