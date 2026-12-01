package com.fiapx.video.application

/** Porta de métricas do envio: a aplicação conta o que aconteceu sem conhecer quem mede (a infraestrutura implementa). */
interface UploadMetrics {

	/** Um envio foi aceito: o objeto está guardado e o vídeo e o evento estão gravados. */
	fun uploadAccepted()

	companion object {
		/** Não mede nada (testes e usos sem métrica). */
		val NONE: UploadMetrics = object : UploadMetrics {
			override fun uploadAccepted() = Unit
		}
	}
}
