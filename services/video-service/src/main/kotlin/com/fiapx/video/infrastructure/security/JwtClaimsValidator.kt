package com.fiapx.video.infrastructure.security

import org.springframework.security.oauth2.core.OAuth2Error
import org.springframework.security.oauth2.core.OAuth2TokenValidator
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult
import org.springframework.security.oauth2.jwt.Jwt
import java.util.UUID

/**
 * Exige o que o serviço precisa do token além da assinatura, da validade e do emissor: `sub` é o UUID do
 * usuário e `email` está presente. Sem isso o token é inválido (401), não um erro mais adiante.
 */
class JwtClaimsValidator : OAuth2TokenValidator<Jwt> {

	override fun validate(token: Jwt): OAuth2TokenValidatorResult {
		val subjectIsUuid = token.subject?.let { runCatching { UUID.fromString(it) }.isSuccess } == true
		val hasEmail = !token.getClaimAsString("email").isNullOrBlank()
		val hasExpiry = token.expiresAt != null
		return if (subjectIsUuid && hasEmail && hasExpiry) OAuth2TokenValidatorResult.success() else OAuth2TokenValidatorResult.failure(INVALID_CLAIMS)
	}

	private companion object {
		val INVALID_CLAIMS = OAuth2Error("invalid_token", "O token precisa de sub (UUID), email e exp.", null)
	}
}
