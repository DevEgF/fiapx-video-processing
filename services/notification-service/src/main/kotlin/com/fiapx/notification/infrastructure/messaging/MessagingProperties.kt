package com.fiapx.notification.infrastructure.messaging

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Propriedades `app.messaging.*` do consumidor. Falha transitória (servidor de e-mail ou banco fora): uma tentativa por
 * espera de [retryDelays] mais a primeira, na mesma entrega (padrão: 3 tentativas, esperas de 1 s e 3 s); esgotadas, a mensagem
 * volta à fila.
 */
@ConfigurationProperties("app.messaging")
data class MessagingProperties(
	val retryDelays: List<Duration> = listOf(Duration.ofSeconds(1), Duration.ofSeconds(3)),
)
