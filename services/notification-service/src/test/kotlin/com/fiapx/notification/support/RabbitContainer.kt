package com.fiapx.notification.support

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
import java.util.UUID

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

	fun purge(queue: String) {
		val response = request("DELETE", "/api/queues/%2F/$queue/contents", null)
		check(response.statusCode() in 200..204) { "purge de $queue falhou: ${response.statusCode()}" }
	}

	/**
	 * Lê e consome as mensagens que estão na fila agora. Consome (`ack_requeue_false`) de propósito: devolver
	 * a mensagem contaria uma entrega a mais e, no limite de entregas da fila, a levaria para a DLQ.
	 */
	private fun drain(queue: String): List<JsonNode> {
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
			received += try {
				drain(queue)
			} catch (_: IOException) {
				emptyList()
			}
			if (received.size < count) Thread.sleep(250)
		}
		return received
	}

	/**
	 * Publica na [exchange] pela API de management, como os publicadores fariam (persistente, JSON, `message_id` próprio).
	 * Devolve se alguma fila recebeu a mensagem.
	 */
	fun publish(exchange: String, routingKey: String, payload: String): Boolean {
		val body = json.writeValueAsString(
			mapOf(
				"properties" to mapOf(
					"delivery_mode" to 2,
					"content_type" to "application/json",
					"message_id" to UUID.randomUUID().toString(),
				),
				"routing_key" to routingKey,
				"payload" to payload,
				"payload_encoding" to "string",
			),
		)
		val response = request("POST", "/api/exchanges/%2F/$exchange/publish", body)
		check(response.statusCode() == 200) { "publicação em $exchange falhou: ${response.statusCode()} ${response.body()}" }
		return json.readTree(response.body())["routed"].asBoolean()
	}

	/** Mensagens prontas na fila agora (contagem exata, por declaração passiva; as não confirmadas não entram). */
	fun depth(queue: String): Int {
		val factory = com.rabbitmq.client.ConnectionFactory().apply {
			host = this@RabbitContainer.host
			port = amqpPort
			setUsername(adminUsername)
			setPassword(adminPassword)
		}
		factory.newConnection().use { connection ->
			connection.createChannel().use { channel -> return channel.queueDeclarePassive(queue).messageCount }
		}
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
