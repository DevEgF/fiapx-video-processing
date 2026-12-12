package com.fiapx.auth

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration

// Sem usuário em memória do Spring Security: o login é do próprio serviço (LoginUseCase), e a
// autoconfiguração criaria um usuário com senha gerada e impressa no log.
@SpringBootApplication(exclude = [UserDetailsServiceAutoConfiguration::class])
class AuthServiceApplication

fun main(args: Array<String>) {
	runApplication<AuthServiceApplication>(*args)
}
