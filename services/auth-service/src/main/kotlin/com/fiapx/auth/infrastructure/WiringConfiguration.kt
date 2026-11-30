package com.fiapx.auth.infrastructure

import com.fiapx.auth.application.LoginUseCase
import com.fiapx.auth.application.RegisterUserUseCase
import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.domain.TokenIssuer
import com.fiapx.auth.domain.UserRepository
import com.fiapx.auth.infrastructure.jwt.JwtProperties
import com.fiapx.auth.infrastructure.jwt.JwtTokenIssuer
import com.fiapx.auth.infrastructure.persistence.UserJpaRepository
import com.fiapx.auth.infrastructure.persistence.UserRepositoryAdapter
import com.fiapx.auth.infrastructure.security.BCryptPasswordHasher
import com.nimbusds.jose.jwk.RSAKey
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/**
 * Liga cada porta do domínio ao seu adaptador e monta os casos de uso, tudo como `@Bean`, num só
 * lugar. Domínio, aplicação e adaptadores não têm anotação de componente do Spring; anotação fica só
 * no que é do próprio Spring (controllers, `@RestControllerAdvice`, `@ConfigurationProperties`,
 * configurações e as interfaces do Spring Data).
 */
@Configuration(proxyBeanMethods = false)
class WiringConfiguration {

	@Bean
	fun clock(): Clock = Clock.systemUTC()

	@Bean
	fun userRepository(jpa: UserJpaRepository): UserRepository = UserRepositoryAdapter(jpa)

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
