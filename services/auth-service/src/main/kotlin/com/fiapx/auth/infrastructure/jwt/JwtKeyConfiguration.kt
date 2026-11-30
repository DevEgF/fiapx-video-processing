package com.fiapx.auth.infrastructure.jwt

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.KeyUse
import com.nimbusds.jose.jwk.RSAKey
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.Resource
import org.springframework.security.converter.RsaKeyConverters

/**
 * Par RSA que assina os tokens. O `kid` é a impressão digital da chave pública (RFC 7638):
 * o mesmo par dá sempre o mesmo `kid`, entre reinícios e entre réplicas.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(JwtProperties::class)
class JwtKeyConfiguration {

	@Bean
	fun jwtSigningKey(properties: JwtProperties): RSAKey {
		val privateKeyLocation = properties.privateKeyLocation
		val publicKeyLocation = properties.publicKeyLocation
		return when {
			privateKeyLocation != null && publicKeyLocation != null -> loadPemPair(privateKeyLocation, publicKeyLocation)
			privateKeyLocation != null || publicKeyLocation != null -> error(
				"Informe as duas localizações da chave do JWT: $PRIVATE_KEY_PROPERTY e $PUBLIC_KEY_PROPERTY.",
			)
			properties.ephemeralKey -> generateEphemeralKey()
			else -> error(
				"Chave do JWT não configurada: informe $PRIVATE_KEY_PROPERTY e $PUBLIC_KEY_PROPERTY " +
					"(arquivos PEM) ou, só em desenvolvimento e testes, $EPHEMERAL_KEY_PROPERTY=true.",
			)
		}
	}

	private fun loadPemPair(privateKeyLocation: Resource, publicKeyLocation: Resource): RSAKey {
		val privateKey = privateKeyLocation.inputStream.use { RsaKeyConverters.pkcs8().convert(it) }
		val publicKey = publicKeyLocation.inputStream.use { RsaKeyConverters.x509().convert(it) }
		check(privateKey.modulus == publicKey.modulus) {
			"A chave pública e a chave privada do JWT não formam um par ($PUBLIC_KEY_PROPERTY, $PRIVATE_KEY_PROPERTY)."
		}
		// O Nimbus recusa assinar RS256 com menos de 2048 bits: falhar aqui, e não no primeiro login.
		check(publicKey.modulus.bitLength() >= MINIMUM_KEY_SIZE) {
			"A chave RSA do JWT tem ${publicKey.modulus.bitLength()} bits; o mínimo é $MINIMUM_KEY_SIZE bits."
		}
		return RSAKey.Builder(publicKey)
			.privateKey(privateKey)
			.keyUse(KeyUse.SIGNATURE)
			.algorithm(JWSAlgorithm.RS256)
			.keyIDFromThumbprint()
			.build()
	}

	private fun generateEphemeralKey(): RSAKey {
		log.warn(
			"{}=true: par RSA gerado em memória. Os tokens deixam de valer a cada reinício; use só em desenvolvimento e testes.",
			EPHEMERAL_KEY_PROPERTY,
		)
		return RSAKeyGenerator(MINIMUM_KEY_SIZE)
			.keyUse(KeyUse.SIGNATURE)
			.algorithm(JWSAlgorithm.RS256)
			.keyIDFromThumbprint(true)
			.generate()
	}

	private companion object {
		const val PRIVATE_KEY_PROPERTY = "app.jwt.private-key-location"
		const val PUBLIC_KEY_PROPERTY = "app.jwt.public-key-location"
		const val EPHEMERAL_KEY_PROPERTY = "app.jwt.ephemeral-key"
		const val MINIMUM_KEY_SIZE = 2048
		val log = LoggerFactory.getLogger(JwtKeyConfiguration::class.java)
	}
}
