package com.fiapx.auth.infrastructure

import com.fiapx.auth.application.LoginUseCase
import com.fiapx.auth.application.RegisterUserUseCase
import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.domain.TokenIssuer
import com.fiapx.auth.domain.UserRepository
import com.fiapx.auth.infrastructure.jwt.JwtProperties
import com.fiapx.auth.infrastructure.jwt.JwtTokenIssuer
import com.fiapx.auth.infrastructure.security.BCryptPasswordHasher
import com.nimbusds.jose.jwk.RSAKey
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * Liga as portas do domínio aos adaptadores e monta os casos de uso. Domínio e aplicação não têm
 * anotação do Spring: tudo o que é framework entra por aqui.
 */
@Configuration(proxyBeanMethods = false)
class UseCaseConfiguration {

	@Bean
	fun clock(): Clock = Clock.systemUTC()

	@Bean
	fun passwordHasher(): PasswordHasher = BCryptPasswordHasher()

	@Bean
	fun tokenIssuer(jwtSigningKey: RSAKey, jwtProperties: JwtProperties, clock: Clock): TokenIssuer =
		JwtTokenIssuer(jwtSigningKey, jwtProperties, clock)

	@Bean
	fun registerUserUseCase(users: UserRepository, passwordHasher: PasswordHasher, clock: Clock) =
		RegisterUserUseCase(users, passwordHasher, clock)

	@Bean
	fun loginUseCase(users: UserRepository, passwordHasher: PasswordHasher, tokenIssuer: TokenIssuer) =
		LoginUseCase(users, passwordHasher, tokenIssuer)
}
