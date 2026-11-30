package com.fiapx.auth.infrastructure.jwt

import com.fiapx.auth.domain.AccessToken
import com.fiapx.auth.domain.TokenIssuer
import com.fiapx.auth.domain.User
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.proc.SecurityContext
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.time.Clock
import java.time.temporal.ChronoUnit

/** Emite o JWT RS256 do contrato: `sub` (id), `email`, `name`, `iss`, `iat` e `exp`, com `kid` no cabeçalho. */
class JwtTokenIssuer(
	private val signingKey: RSAKey,
	private val properties: JwtProperties,
	private val clock: Clock,
) : TokenIssuer {

	private val encoder = NimbusJwtEncoder(ImmutableJWKSet<SecurityContext>(JWKSet(signingKey)))

	override fun issue(user: User): AccessToken {
		// O JWT guarda segundos inteiros; truncar aqui deixa `exp` - `iat` exatamente igual à validade.
		val issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS)
		val claims = JwtClaimsSet.builder()
			.issuer(properties.issuer)
			.subject(user.id.toString())
			.issuedAt(issuedAt)
			.expiresAt(issuedAt.plus(properties.timeToLive))
			.claim("email", user.email)
			.claim("name", user.name)
			.build()
		val header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(signingKey.keyID).build()
		val jwt = encoder.encode(JwtEncoderParameters.from(header, claims))
		return AccessToken(jwt.tokenValue, properties.timeToLive.seconds)
	}
}
