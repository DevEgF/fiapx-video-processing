package com.fiapx.video.support

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors

/**
 * O papel do auth-service nos testes: um par RSA gerado na hora, o JWKS com a chave pública servido
 * por HTTP (é de lá que o video-service busca a chave, como no cluster) e a emissão de tokens, válidos
 * ou com cada defeito que a validação precisa recusar. Nenhuma chave fica escrita no repositório.
 */
object TestJwt {

	const val ISSUER = "fiapx-auth"

	private val signingKey: RSAKey = newKey()
	private val otherKey: RSAKey = newKey()

	private val server: HttpServer by lazy {
		HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
			createContext("/.well-known/jwks.json") { exchange ->
				val body = JWKSet(signingKey.toPublicJWK()).toString().toByteArray()
				exchange.responseHeaders.add("Content-Type", "application/json")
				exchange.sendResponseHeaders(200, body.size.toLong())
				exchange.responseBody.use { it.write(body) }
			}
			executor = Executors.newCachedThreadPool { runnable -> Thread(runnable).apply { isDaemon = true } }
			start()
		}
	}

	val jwksUri: String
		get() = "http://127.0.0.1:${server.address.port}/.well-known/jwks.json"

	/** Token válido para o usuário dado (uma hora de validade, emissor `fiapx-auth`). */
	fun token(
		userId: UUID = UUID.randomUUID(),
		email: String? = TestData.uniqueEmail(),
		issuer: String = ISSUER,
		expiresAt: Instant? = Instant.now().plus(Duration.ofHours(1)),
		subject: String? = userId.toString(),
		signedWithOtherKey: Boolean = false,
		sameKidAsTrustedKey: Boolean = false,
	): String {
		val claims = JWTClaimsSet.Builder()
			.issuer(issuer)
			.issueTime(Date.from(Instant.now().minusSeconds(5)))
		expiresAt?.let { claims.expirationTime(Date.from(it)) }
		subject?.let { claims.subject(it) }
		email?.let { claims.claim("email", it) }
		claims.claim("name", "Pessoa de Teste")
		val key = if (signedWithOtherKey) otherKey else signingKey
		val kid = if (signedWithOtherKey && sameKidAsTrustedKey) signingKey.keyID else key.keyID
		val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.RS256).keyID(kid).build(), claims.build())
		jwt.sign(RSASSASigner(key))
		return jwt.serialize()
	}

	fun expiredToken(): String = token(expiresAt = Instant.now().minus(Duration.ofHours(2)))

	private fun newKey(): RSAKey = RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate()
}
