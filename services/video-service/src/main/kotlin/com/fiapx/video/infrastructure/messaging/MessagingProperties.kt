package com.fiapx.video.infrastructure.messaging

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Propriedades `app.messaging.*` dos consumidores. Falha transitória (banco fora): [retryAttempts] tentativas locais
 * por entrega, com espera de [retryInitialDelay] que dobra a cada tentativa até [retryMaxDelay]; esgotadas, a mensagem
 * volta à fila. Os valores padrão são 5 tentativas, de 1 s até 10 s.
 */
@ConfigurationProperties("app.messaging")
data class MessagingProperties(
	val retryAttempts: Int = 5,
	val retryInitialDelay: Duration = Duration.ofSeconds(1),
	val retryMaxDelay: Duration = Duration.ofSeconds(10),
) {
	init {
		require(retryAttempts >= 1) { "app.messaging.retry-attempts deve ser pelo menos 1" }
	}
}
