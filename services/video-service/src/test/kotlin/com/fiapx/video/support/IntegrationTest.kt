package com.fiapx.video.support

import com.fiapx.video.infrastructure.storage.S3Clients
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.rabbitmq.RabbitMQContainer
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

/**
 * Base dos testes de integração: a aplicação inteira numa porta aleatória, contra o PostgreSQL, o
 * RabbitMQ (com a topologia canônica) e o servidor S3 reais (as mesmas imagens da plataforma), e com
 * o JWKS servido por [TestJwt]. Nada é substituído por dublê.
 *
 * Os contêineres vêm de [TestInfrastructure] e sobem uma vez por JVM; todas as classes que herdam
 * daqui têm a mesma configuração e compartilham um único contexto do Spring. O agendador do outbox
 * fica desligado: os testes chamam `OutboxRelay.publishPending()` quando querem a publicação.
 * Cada teste usa dados próprios (e-mails e ids únicos) em vez de limpar o banco.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestHooksConfiguration::class)
abstract class IntegrationTest {

	@LocalServerPort
	protected var port: Int = 0

	protected val json: JsonMapper = JsonMapper.builder().build()

	private val http: HttpClient = HttpClient.newHttpClient()

	protected fun get(path: String, token: String? = null): HttpResponse<String> =
		send(request(path, token).GET())

	protected fun delete(path: String, token: String? = null): HttpResponse<String> =
		send(request(path, token).DELETE())

	/** GET que devolve os bytes do corpo (para o download do zip, que não é texto). */
	protected fun getBytes(path: String, token: String? = null): HttpResponse<ByteArray> =
		http.send(request(path, token).GET().build(), HttpResponse.BodyHandlers.ofByteArray())

	protected fun postText(path: String, text: String, token: String? = null): HttpResponse<String> =
		send(request(path, token).header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString(text)))

	/** Envio multipart com a parte [partName] (o campo `file` do contrato) e o conteúdo dado. */
	protected fun upload(
		token: String?,
		filename: String,
		content: ByteArray,
		partName: String = "file",
	): HttpResponse<String> {
		val boundary = "----fiapx-${UUID.randomUUID()}"
		val body = ByteArrayOutputStream().apply {
			write("--$boundary\r\n".toByteArray())
			write("Content-Disposition: form-data; name=\"$partName\"; filename=\"$filename\"\r\n".toByteArray())
			write("Content-Type: application/octet-stream\r\n\r\n".toByteArray())
			write(content)
			write("\r\n--$boundary--\r\n".toByteArray())
		}.toByteArray()
		return send(
			request("/videos", token)
				.header("Content-Type", "multipart/form-data; boundary=$boundary")
				.POST(HttpRequest.BodyPublishers.ofByteArray(body)),
		)
	}

	/** Envio multipart em pedaços (`Transfer-Encoding: chunked`, sem `Content-Length`), em HTTP/1.1. */
	protected fun uploadChunked(token: String?, filename: String, content: ByteArray): HttpResponse<String> {
		val boundary = "----fiapx-${UUID.randomUUID()}"
		val body = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$filename\"\r\n\r\n".toByteArray() +
			content + "\r\n--$boundary--\r\n".toByteArray()
		val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
		val request = HttpRequest.newBuilder(uri("/videos"))
			.header("Content-Type", "multipart/form-data; boundary=$boundary")
			.apply { token?.let { header("Authorization", "Bearer $it") } }
			.POST(HttpRequest.BodyPublishers.ofInputStream { body.inputStream() })
			.build()
		return client.send(request, HttpResponse.BodyHandlers.ofString())
	}

	protected fun bodyOf(response: HttpResponse<String>): JsonNode = json.readTree(response.body())

	protected fun uri(path: String): URI = URI.create("http://localhost:$port$path")

	private fun request(path: String, token: String?): HttpRequest.Builder =
		HttpRequest.newBuilder(uri(path)).apply { token?.let { header("Authorization", "Bearer $it") } }

	private fun send(request: HttpRequest.Builder): HttpResponse<String> =
		http.send(request.build(), HttpResponse.BodyHandlers.ofString())

	companion object {
		@ServiceConnection
		@JvmStatic
		val postgres: PostgreSQLContainer = TestInfrastructure.postgres

		@ServiceConnection
		@JvmStatic
		val rabbit: RabbitMQContainer = TestInfrastructure.rabbit

		/** Cliente S3 do próprio teste, para conferir o que a aplicação gravou no bucket. */
		val s3: S3Client by lazy {
			S3Clients.create(storageProperties()).also { TestInfrastructure.ensureBucket(it) }
		}

		@DynamicPropertySource
		@JvmStatic
		fun applicationProperties(registry: DynamicPropertyRegistry) {
			val storage = storageProperties()
			s3 // garante o bucket antes de o contexto subir
			registry.add("app.storage.endpoint") { storage.endpoint }
			registry.add("app.storage.bucket") { storage.bucket }
			registry.add("app.storage.access-key", storage::accessKey)
			registry.add("app.storage.secret-key", storage::secretKey)
			registry.add("app.auth.jwks-uri") { TestJwt.jwksUri }
			registry.add("app.upload.max-size") { "64KB" }
			registry.add("app.outbox.enabled") { "false" }
			// Esperas curtas entre as tentativas locais dos consumidores (em produção, de 1 s a 10 s).
			registry.add("app.messaging.retry-initial-delay") { "20ms" }
			registry.add("app.messaging.retry-max-delay") { "100ms" }
		}

		private fun storageProperties() = TestInfrastructure.storageProperties()
	}
}
