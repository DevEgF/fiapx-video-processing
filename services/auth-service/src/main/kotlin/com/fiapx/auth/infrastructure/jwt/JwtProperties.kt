package com.fiapx.auth.infrastructure.jwt

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.core.io.Resource
import java.time.Duration

/**
 * Propriedades `app.jwt.*`. As localizações são recursos do Spring (no cluster,
 * `file:/etc/fiapx/jwt/private.pem` e `file:/etc/fiapx/jwt/public.pem`, do Secret `jwt-keys`).
 * Sem elas a aplicação não sobe, a menos que [ephemeralKey] esteja ligado (só local e testes).
 */
@ConfigurationProperties("app.jwt")
data class JwtProperties(
	val privateKeyLocation: Resource? = null,
	val publicKeyLocation: Resource? = null,
	val ephemeralKey: Boolean = false,
	val issuer: String = "fiapx-auth",
	val timeToLive: Duration = Duration.ofSeconds(3600),
)
