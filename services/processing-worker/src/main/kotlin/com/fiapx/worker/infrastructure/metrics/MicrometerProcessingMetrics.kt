package com.fiapx.worker.infrastructure.metrics

import com.fiapx.worker.application.ProcessingMetrics
import com.fiapx.worker.application.ProcessingResult
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import java.time.Duration

/**
 * `fiapx_videos_processed_total{result}` e `fiapx_video_processing_seconds` (com histograma, para p50 e p95 no painel). As três
 * séries do contador nascem em zero na subida: sem isso `increase()` não devolve nada até o primeiro vídeo de cada tipo.
 * O rótulo `result` tem só três valores fixos; nada de id de vídeo ou de usuário.
 */
class MicrometerProcessingMetrics(registry: MeterRegistry) : ProcessingMetrics {

	private val counters: Map<ProcessingResult, Counter> = ProcessingResult.entries.associateWith {
		Counter.builder("fiapx.videos.processed")
			.description("Processamentos de vídeo terminados, por desfecho")
			.tag("result", it.label)
			.register(registry)
	}

	private val timer: Timer = Timer.builder("fiapx.video.processing")
		.description("Tempo de cada processamento de vídeo")
		.publishPercentileHistogram()
		.minimumExpectedValue(Duration.ofMillis(100))
		.maximumExpectedValue(Duration.ofMinutes(10))
		.register(registry)

	override fun processed(result: ProcessingResult, elapsed: Duration) {
		counters.getValue(result).increment()
		timer.record(elapsed)
	}
}
