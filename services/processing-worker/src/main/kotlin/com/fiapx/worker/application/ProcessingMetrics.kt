package com.fiapx.worker.application

import java.time.Duration

/** Desfecho de um processamento, como aparece no rótulo `result` da métrica. */
enum class ProcessingResult(val label: String) {
	/** Zip enviado e `video.processing.completed` publicado. */
	COMPLETED("completed"),

	/** Falha definitiva: `video.processing.failed` publicado. */
	FAILED("failed"),

	/** Falha que se repete: a mensagem voltou à fila. */
	RETRY("retry"),
}

/** Porta de métricas do processamento: a aplicação conta o que aconteceu sem conhecer quem mede. */
interface ProcessingMetrics {

	/** Um processamento terminou com [result] depois de [elapsed]. */
	fun processed(result: ProcessingResult, elapsed: Duration)

	companion object {
		/** Não mede nada (testes e usos sem métrica). */
		val NONE: ProcessingMetrics = object : ProcessingMetrics {
			override fun processed(result: ProcessingResult, elapsed: Duration) = Unit
		}
	}
}
