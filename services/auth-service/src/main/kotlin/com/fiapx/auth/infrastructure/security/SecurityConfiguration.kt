package com.fiapx.auth.infrastructure.security

import com.fiapx.auth.presentation.JsonAccessDeniedHandler
import com.fiapx.auth.presentation.JsonAuthenticationEntryPoint
import com.fiapx.auth.presentation.SecurityRejection
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.web.SecurityFilterChain
import tools.jackson.databind.json.JsonMapper

/**
 * API sem estado: sem sessão e sem CSRF (não há cookie de autenticação). Só cadastro, login, a
 * chave pública, a saúde e as métricas do Actuator ficam abertos, cada um no seu método; qualquer outra
 * requisição recebe 403 `FORBIDDEN` com o corpo `{code, message}`.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration {

	@Bean
	fun securityFilterChain(http: HttpSecurity, jsonMapper: JsonMapper): SecurityFilterChain {
		http.csrf { it.disable() }
		http.sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
		http.authorizeHttpRequests { authorize ->
			authorize.requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
			authorize.requestMatchers(HttpMethod.GET, "/.well-known/jwks.json").permitAll()
			authorize.requestMatchers(HttpMethod.GET, "/actuator/health/**", "/actuator/prometheus").permitAll()
			authorize.anyRequest().denyAll()
		}
		// Este serviço não autentica ninguém: requisição anônima negada é 403, não 401.
		http.exceptionHandling {
			it.authenticationEntryPoint(JsonAuthenticationEntryPoint(jsonMapper, SecurityRejection.FORBIDDEN))
			it.accessDeniedHandler(JsonAccessDeniedHandler(jsonMapper))
		}
		return http.build()
	}
}
