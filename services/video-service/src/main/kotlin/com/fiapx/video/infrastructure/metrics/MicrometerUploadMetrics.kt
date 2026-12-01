package com.fiapx.video.infrastructure.metrics

import com.fiapx.video.application.UploadMetrics
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry

/** `fiapx_videos_uploaded_total`: o contador nasce em zero na subida, para a série existir antes do primeiro envio. */
class MicrometerUploadMetrics(registry: MeterRegistry) : UploadMetrics {

	private val uploaded: Counter = Counter.builder("fiapx.videos.uploaded")
		.description("Vídeos aceitos para processamento")
		.register(registry)

	override fun uploadAccepted() = uploaded.increment()
}
