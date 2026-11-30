package com.fiapx.auth.infrastructure.security

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain

/**
 * API sem estado: sem sessão e sem CSRF (não há cookie de autenticação). Só cadastro, login, a
 * chave pública e a saúde do Actuator ficam abertos; qualquer outra rota é negada (403).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration {

	@Bean
	fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
		http.csrf { it.disable() }
		http.sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
		http.authorizeHttpRequests { authorize ->
			authorize.requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
			authorize.requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
			authorize.requestMatchers(HttpMethod.GET, "/actuator/health/**").permitAll()
			authorize.anyRequest().denyAll()
		}
		return http.build()
	}
}
