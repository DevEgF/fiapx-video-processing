package com.fiapx.auth.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * Base dos testes de integração: a aplicação inteira numa porta aleatória, contra o PostgreSQL
 * real (a mesma imagem da plataforma) e com o par RSA lido de arquivos PEM, como no cluster.
 *
 * O contêiner e os arquivos de chave vivem no companion: sobem uma vez por JVM, e todas as classes
 * que herdam daqui têm a mesma configuração, portanto compartilham um único contexto do Spring.
 * Cada teste usa e-mails próprios ([TestData.uniqueEmail]) em vez de limpar o banco.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
abstract class IntegrationTest {

	@LocalServerPort
	protected var port: Int = 0

	protected val json: JsonMapper = JsonMapper.builder().build()

	private val http: HttpClient = HttpClient.newHttpClient()

	protected fun get(path: String): HttpResponse<String> = send(HttpRequest.newBuilder(uri(path)).GET())

	/** POST com o corpo serializado em JSON (mapas montados no teste, sem JSON literal com senha). */
	protected fun postJson(path: String, body: Any): HttpResponse<String> = postRaw(path, json.writeValueAsString(body))

	protected fun postRaw(path: String, rawBody: String): HttpResponse<String> = post(path, rawBody, "application/json")

	protected fun postText(path: String, text: String): HttpResponse<String> = post(path, text, "text/plain")

	private fun post(path: String, body: String, contentType: String): HttpResponse<String> =
		send(
			HttpRequest.newBuilder(uri(path))
				.header("Content-Type", contentType)
				.POST(HttpRequest.BodyPublishers.ofString(body)),
		)

	protected fun register(name: String, email: String, password: String): HttpResponse<String> =
		postJson("/auth/register", mapOf("name" to name, "email" to email, "password" to password))

	protected fun login(email: String, password: String): HttpResponse<String> =
		postJson("/auth/login", mapOf("email" to email, "password" to password))

	protected fun bodyOf(response: HttpResponse<String>): JsonNode = json.readTree(response.body())

	protected fun uri(path: String): URI = URI.create("http://localhost:$port$path")

	private fun send(request: HttpRequest.Builder): HttpResponse<String> =
		http.send(request.build(), HttpResponse.BodyHandlers.ofString())

	companion object {
		@ServiceConnection
		@JvmStatic
		val postgres: PostgreSQLContainer = PostgreSQLContainer("postgres:17.9-alpine").apply { start() }

		private val keyFiles = TestRsaKeys.writePemFiles()

		@DynamicPropertySource
		@JvmStatic
		fun jwtKeyLocations(registry: DynamicPropertyRegistry) {
			registry.add("app.jwt.private-key-location") { "file:${keyFiles.privateKey}" }
			registry.add("app.jwt.public-key-location") { "file:${keyFiles.publicKey}" }
		}
	}
}
