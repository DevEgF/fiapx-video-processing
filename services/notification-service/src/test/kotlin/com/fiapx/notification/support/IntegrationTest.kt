package com.fiapx.notification.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.rabbitmq.RabbitMQContainer
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Base dos testes de integração: a aplicação inteira numa porta aleatória, contra o PostgreSQL e o RabbitMQ reais (as mesmas
 * imagens da plataforma, com a topologia canônica) e um servidor SMTP real (GreenMail). Nada é substituído por dublê; os
 * ganchos de [TestHooks] só observam ou injetam falha no envio. Os contêineres sobem uma vez por JVM e todas as classes que
 * herdam daqui compartilham um único contexto do Spring. Cada teste usa dados próprios (ids e e-mails únicos) em vez de
 * limpar o banco.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestHooksConfiguration::class)
abstract class IntegrationTest {

	@LocalServerPort
	protected var port: Int = 0

	protected val json: JsonMapper = JsonMapper.builder().build()

	private val http: HttpClient = HttpClient.newHttpClient()

	protected fun get(path: String): HttpResponse<String> =
		http.send(HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).GET().build(), HttpResponse.BodyHandlers.ofString())

	companion object {
		@ServiceConnection
		@JvmStatic
		val postgres: PostgreSQLContainer = TestInfrastructure.postgres

		@ServiceConnection
		@JvmStatic
		val rabbit: RabbitMQContainer = TestInfrastructure.rabbit

		@DynamicPropertySource
		@JvmStatic
		fun applicationProperties(registry: DynamicPropertyRegistry) {
			registry.add("spring.mail.host") { "127.0.0.1" }
			registry.add("spring.mail.port") { TestInfrastructure.smtp.port }
			// Sem espera entre as tentativas locais (em produção, 1 s e 3 s).
			registry.add("app.messaging.retry-delays") { "0s,0s" }
			registry.add("app.messaging.record-delays") { "0s,0s" }
		}
	}
}
