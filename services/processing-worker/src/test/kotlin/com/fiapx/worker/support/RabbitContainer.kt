package com.fiapx.worker.support

import org.testcontainers.rabbitmq.RabbitMQContainer
import org.testcontainers.utility.DockerImageName
import org.testcontainers.utility.MountableFile
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Base64

/**
 * RabbitMQ real (a mesma imagem do cluster) com a topologia canônica, `infra/k8s/base/rabbitmq/definitions.json`,
 * importada por `rabbitmqctl`. Os métodos de apoio usam a API de management para os testes olharem as filas.
 */
class RabbitContainer : RabbitMQContainer(DockerImageName.parse("rabbitmq:4.2.9-management-alpine")) {

	private val json = JsonMapper.builder().build()
	private val http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

	init {
		withCopyFileToContainer(MountableFile.forHostPath(RepositoryRoot.file(DEFINITIONS)), CONTAINER_DEFINITIONS)
	}

	/** Importa a topologia; chamado uma vez, depois da subida. */
	fun importDefinitions() {
		val result = execInContainer("rabbitmqctl", "import_definitions", CONTAINER_DEFINITIONS)
		check(result.exitCode == 0) { "import_definitions falhou: ${result.stderr}" }
	}

	/** Derruba o aplicativo RabbitMQ dentro do contêiner: o broker recusa conexões, a porta mapeada continua. */
	fun stopBroker() {
		val result = execInContainer("rabbitmqctl", "stop_app")
		check(result.exitCode == 0) { "stop_app falhou: ${result.stderr}" }
	}

	fun startBroker() {
		val result = execInContainer("rabbitmqctl", "start_app")
		check(result.exitCode == 0) { "start_app falhou: ${result.stderr}" }
	}

	/**
	 * Executa [block] com o broker fora do ar e o religa no fim. O cliente do RabbitMQ registra um WARN quando a
	 * conexão cai de repente (esperado aqui); a captura o mantém fora da saída dos testes.
	 */
	fun <T> withBrokerDown(block: () -> T): T =
		LogCapture.capturing("com.rabbitmq.client.impl.ForgivingExceptionHandler") {
			stopBroker()
			try {
				block()
			} finally {
				startBroker()
			}
		}

	/**
	 * Publica pela API de management (sem cliente AMQP do teste) na exchange `fiapx.video`, como o video-service faz:
	 * persistente, JSON, `message_id` = [messageId]. Falha se a mensagem não tiver rota.
	 */
	fun publish(routingKey: String, payload: String, messageId: String = java.util.UUID.randomUUID().toString()) {
		val body = json.writeValueAsString(
			mapOf(
				"properties" to mapOf("delivery_mode" to 2, "content_type" to "application/json", "message_id" to messageId),
				"routing_key" to routingKey,
				"payload" to payload,
				"payload_encoding" to "string",
			),
		)
		val response = request("POST", "/api/exchanges/%2F/fiapx.video/publish", body)
		check(response.statusCode() == 200 && json.readTree(response.body())["routed"].asBoolean()) {
			"publicação de $routingKey sem rota ou recusada: ${response.statusCode()} ${response.body()}"
		}
	}

	/** Mensagens da fila (prontas e sem confirmação), como a API de management as conta. */
	fun depth(queue: String): Int {
		val response = request("GET", "/api/queues/%2F/$queue", null)
		check(response.statusCode() == 200) { "consulta de $queue falhou: ${response.statusCode()}" }
		val node = json.readTree(response.body())
		return node["messages_ready"].asInt() + node["messages_unacknowledged"].asInt()
	}

	/** Espera a fila ficar sem mensagens nenhuma (nem sem confirmação) por [timeoutMillis]. */
	fun awaitEmpty(queue: String, timeoutMillis: Long = 30_000): Boolean {
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (System.currentTimeMillis() < deadline) {
			if (depth(queue) == 0) return true
			Thread.sleep(250)
		}
		return false
	}

	/** Fecha à força todas as conexões de clientes: o que o broker vê quando um worker morre. */
	fun closeConnections() {
		val response = request("GET", "/api/connections", null)
		check(response.statusCode() == 200) { "listagem de conexões falhou: ${response.statusCode()}" }
		for (connection in json.readTree(response.body())) {
			val name = java.net.URLEncoder.encode(connection["name"].stringValue(), Charsets.UTF_8).replace("+", "%20")
			request("DELETE", "/api/connections/$name", null)
		}
	}

	fun purge(queue: String) {
		val response = request("DELETE", "/api/queues/%2F/$queue/contents", null)
		check(response.statusCode() in 200..204) { "purge de $queue falhou: ${response.statusCode()}" }
	}

	/**
	 * Lê e consome as mensagens que estão na fila agora. Consome (`ack_requeue_false`) de propósito: devolver
	 * a mensagem contaria uma entrega a mais e, no limite de entregas da fila, a levaria para a DLQ.
	 */
	fun drain(queue: String): List<JsonNode> {
		val body = json.writeValueAsString(mapOf("count" to 100, "ackmode" to "ack_requeue_false", "encoding" to "auto"))
		val response = request("POST", "/api/queues/%2F/$queue/get", body)
		check(response.statusCode() == 200) { "leitura de $queue falhou: ${response.statusCode()}" }
		return json.readTree(response.body()).toList()
	}

	/** Espera até [count] mensagens aparecerem na fila (consumindo-as) e devolve todas as que chegaram. */
	fun awaitMessages(queue: String, count: Int, timeoutMillis: Long = 60_000): List<JsonNode> {
		val received = mutableListOf<JsonNode>()
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (received.size < count && System.currentTimeMillis() < deadline) {
			// A API de management também reinicia com o broker: falha transitória não encerra a espera.
			received += try {
				drain(queue)
			} catch (_: IOException) {
				emptyList()
			} catch (_: IllegalStateException) {
				emptyList()
			}
			if (received.size < count) Thread.sleep(250)
		}
		return received
	}

	private fun request(method: String, path: String, body: String?): HttpResponse<String> {
		val credentials = Base64.getEncoder().encodeToString("$adminUsername:$adminPassword".toByteArray())
		val builder = HttpRequest.newBuilder(URI.create("http://$host:${getMappedPort(MANAGEMENT_PORT)}$path"))
			.header("Authorization", "Basic $credentials")
			.header("Content-Type", "application/json")
		val publisher = if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body)
		return http.send(builder.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString())
	}

	private companion object {
		const val DEFINITIONS = "infra/k8s/base/rabbitmq/definitions.json"
		const val CONTAINER_DEFINITIONS = "/tmp/definitions.json"
		const val MANAGEMENT_PORT = 15672
	}
}
