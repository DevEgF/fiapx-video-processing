package com.fiapx.notification.infrastructure.mail

import org.springframework.boot.context.properties.ConfigurationProperties

/** Propriedades `app.mail.*`: o remetente e o fuso em que a data do evento aparece no e-mail. O servidor é `spring.mail.*`. */
@ConfigurationProperties("app.mail")
data class MailProperties(
	val from: String = "nao-responda@fiapx.local",
	val zone: String = "America/Sao_Paulo",
)
