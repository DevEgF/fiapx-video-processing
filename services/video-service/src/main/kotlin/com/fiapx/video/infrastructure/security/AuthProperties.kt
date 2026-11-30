package com.fiapx.video.infrastructure.security

import org.springframework.boot.context.properties.ConfigurationProperties

/**
 * Propriedades `app.auth.*`: de onde vêm as chaves públicas do auth-service (JWKS, só dentro do cluster)
 * e quem é o emissor aceito. No cluster, `APP_AUTH_JWKS_URI`.
 */
@ConfigurationProperties("app.auth")
data class AuthProperties(
	val jwksUri: String = "http://auth-service:8080/.well-known/jwks.json",
	val issuer: String = "fiapx-auth",
)
