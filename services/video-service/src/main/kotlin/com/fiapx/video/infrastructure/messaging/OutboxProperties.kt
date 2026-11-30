package com.fiapx.video.infrastructure.messaging

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/**
 * Propriedades `app.outbox.*`. [enabled] liga o agendamento do relé (desligado nos testes, que chamam
 * `publishPending()` direto); [pollInterval] é a espera entre uma rodada e outra; [confirmTimeout] é quanto
 * esperar a confirmação do broker por mensagem.
 */
@ConfigurationProperties("app.outbox")
data class OutboxProperties(
	val enabled: Boolean = true,
	val pollInterval: Duration = Duration.ofSeconds(1),
	val batchSize: Int = 50,
	val confirmTimeout: Duration = Duration.ofSeconds(5),
	val exchange: String = "fiapx.video",
)
