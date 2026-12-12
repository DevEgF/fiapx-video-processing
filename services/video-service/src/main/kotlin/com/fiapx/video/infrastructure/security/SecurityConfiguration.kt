package com.fiapx.video.infrastructure.security

import com.fiapx.video.application.UploadAdmission
import com.fiapx.video.infrastructure.UploadProperties
import com.fiapx.video.presentation.JsonAccessDeniedHandler
import com.fiapx.video.presentation.JsonAuthenticationEntryPoint
import com.fiapx.video.presentation.SecurityRejection
import com.fiapx.video.presentation.UploadAdmissionFilter
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtValidators
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import tools.jackson.databind.json.JsonMapper

/**
 * Servidor de recursos JWT, sem estado: sem sessão e sem CSRF (não há cookie de autenticação). A assinatura
 * RS256 é conferida com as chaves do JWKS do auth-service; valem também a validade e o emissor. Só a saúde
 * e as métricas (`/actuator/prometheus`, alcançável só dentro do cluster) do Actuator ficam abertas; as rotas de vídeo exigem token, e qualquer outra rota é negada. Sem autenticação
 * válida a resposta é 401 `UNAUTHORIZED`, e negada a um usuário autenticado, 403 `FORBIDDEN`, ambas com o
 * corpo `{code, message}`.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
class SecurityConfiguration {

	@Bean
	fun securityFilterChain(
		http: HttpSecurity,
		jsonMapper: JsonMapper,
		jwtDecoder: JwtDecoder,
		admission: UploadAdmission,
		upload: UploadProperties,
	): SecurityFilterChain {
		val entryPoint = JsonAuthenticationEntryPoint(jsonMapper, SecurityRejection.UNAUTHORIZED)
		val accessDenied = JsonAccessDeniedHandler(jsonMapper)
		http.csrf { it.disable() }
		http.sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
		http.authorizeHttpRequests { authorize ->
			authorize.requestMatchers(HttpMethod.GET, "/actuator/health/**", "/actuator/prometheus").permitAll()
			authorize.requestMatchers("/videos", "/videos/**").authenticated()
			authorize.anyRequest().denyAll()
		}
		http.oauth2ResourceServer { resourceServer ->
			resourceServer.jwt { it.decoder(jwtDecoder) }
			resourceServer.authenticationEntryPoint(entryPoint)
			resourceServer.accessDeniedHandler(accessDenied)
		}
		http.exceptionHandling {
			it.authenticationEntryPoint(entryPoint)
			it.accessDeniedHandler(accessDenied)
		}
		// Admissão do envio: depois da autorização (sem token, 401 e nenhuma reserva) e antes de o multipart ser lido.
		// O filtro não é um bean: um Filter bean seria registrado também fora desta cadeia.
		http.addFilterAfter(UploadAdmissionFilter(admission, upload.maxRequestBytes(), jsonMapper), AuthorizationFilter::class.java)
		return http.build()
	}

	@Bean
	fun jwtDecoder(properties: AuthProperties): JwtDecoder =
		NimbusJwtDecoder.withJwkSetUri(properties.jwksUri).build().apply {
			setJwtValidator(DelegatingOAuth2TokenValidator(JwtValidators.createDefaultWithIssuer(properties.issuer), JwtClaimsValidator()))
		}
}
