package com.fiapx.notification.infrastructure.messaging

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Propriedades `app.messaging.*` do consumidor. Falha transitória (servidor de e-mail ou banco fora): uma tentativa por
 * espera de [retryDelays] mais a primeira, na mesma entrega (padrão: 4 tentativas, esperas de 2 s, 10 s e 30 s); esgotadas, a mensagem
 * volta à fila. Com as 3 entregas da fila, o servidor de e-mail pode ficar cerca de 2 minutos fora sem que o
 * aviso se perca. [recordDelays]: se a transação falhar depois de o e-mail sair, a linha é gravada de novo (só o `INSERT`)
 * com estas esperas, sem enviar outra vez.
 */
@ConfigurationProperties("app.messaging")
data class MessagingProperties(
	val retryDelays: List<Duration> = listOf(Duration.ofSeconds(2), Duration.ofSeconds(10), Duration.ofSeconds(30)),
	val recordDelays: List<Duration> = listOf(Duration.ofMillis(200), Duration.ofSeconds(1)),
)
