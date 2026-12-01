package com.fiapx.notification.application

/** Desfecho de um aviso, como aparece no rótulo `result` da métrica. */
enum class NotificationResult(val label: String) {
	/** O e-mail saiu e a linha foi gravada. */
	SENT("sent"),

	/** Já havia aviso para o vídeo: nada foi enviado. */
	DUPLICATE("duplicate"),

	/** O envio falhou (a mensagem será repetida ou irá para a fila de mensagens mortas). */
	FAILED("failed"),
}

/** Porta de métricas dos avisos: a aplicação conta o que aconteceu sem conhecer quem mede. */
interface NotificationMetrics {

	fun notified(result: NotificationResult)

	companion object {
		/** Não mede nada (testes e usos sem métrica). */
		val NONE: NotificationMetrics = object : NotificationMetrics {
			override fun notified(result: NotificationResult) = Unit
		}
	}
}
