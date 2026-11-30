package com.fiapx.auth.presentation

import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** Chave pública para os outros serviços validarem o token (só parâmetros públicos: kty, n, e, kid, use, alg). */
@RestController
class JwksController(jwtSigningKey: RSAKey) {

	private val publicKeySet: Map<String, Any> = JWKSet(jwtSigningKey.toPublicJWK()).toJSONObject(true)

	@GetMapping("/.well-known/jwks.json", produces = [MediaType.APPLICATION_JSON_VALUE])
	fun jwks(): Map<String, Any> = publicKeySet
}
