package com.fiapx.video.support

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
	 * conexão cai de repente, e cada consumidor do serviço outro ao perdê-la (esperados aqui); a captura os mantém
	 * fora da saída dos testes.
	 */
	fun <T> withBrokerDown(block: () -> T): T =
		LogCapture.capturing("com.rabbitmq.client.impl.ForgivingExceptionHandler", "org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer") { logs ->
			stopBroker()
			try {
				block()
			} finally {
				startBroker()
				// Os consumidores do serviço reconectam por conta própria (a cada 5 s); os avisos dessa recuperação ainda
				// fazem parte da queda, então a captura só fecha quando eles voltaram.
				try {
					awaitConsumers("video.status" to 2, "video.process.dlq" to 1)
				} catch (failure: IllegalStateException) {
					// Para diagnosticar: o que os contêineres registraram enquanto o broker voltava.
					throw IllegalStateException("${failure.message}; registros dos contêineres: ${logs.events.map { it.level.toString() + " " + it.formattedMessage }.distinct()}", failure)
				}
			}
		}

	/** Espera cada fila voltar a ter o número de consumidores do serviço (declaração passiva, repetida enquanto o broker sobe). */
	private fun awaitConsumers(vararg queues: Pair<String, Int>, timeoutMillis: Long = 60_000) {
		val deadline = System.currentTimeMillis() + timeoutMillis
		for ((queue, expected) in queues) {
			var reached = false
			while (!reached && System.currentTimeMillis() < deadline) {
				val consumers = try {
					queueInfo(queue).consumerCount
				} catch (_: IOException) {
					0
				} catch (_: com.rabbitmq.client.ShutdownSignalException) {
					0
				}
				reached = consumers >= expected
				if (!reached) Thread.sleep(250)
			}
			check(reached) { "os consumidores de $queue não voltaram em ${timeoutMillis / 1000} s (esperava $expected)" }
		}
	}

	/** A policy efetiva da fila (`effective_policy_definition` da API de management); `null` se nenhuma casa. */
	fun effectivePolicy(queue: String): JsonNode? {
		val response = request("GET", "/api/queues/%2F/$queue", null)
		check(response.statusCode() == 200) { "consulta de $queue falhou: ${response.statusCode()}" }
		val definition = json.readTree(response.body())["effective_policy_definition"]
		return definition?.takeIf { it.isObject && it.size() > 0 }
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

	/**
	 * Publica na [exchange] pela API de management, como o worker faria (persistente, JSON, `message_id` próprio).
	 * Devolve se alguma fila recebeu a mensagem. [headers] entram nas propriedades (por exemplo `x-death`, que o
	 * broker coloca nas mensagens mortas).
	 */
	fun publish(exchange: String, routingKey: String, payload: String, headers: Map<String, Any> = emptyMap()): Boolean {
		val body = json.writeValueAsString(
			mapOf(
				"properties" to mapOf(
					"delivery_mode" to 2,
					"content_type" to "application/json",
					"message_id" to UUID.randomUUID().toString(),
					"headers" to headers,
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
	fun depth(queue: String): Int = queueInfo(queue).messageCount

	private fun queueInfo(queue: String): com.rabbitmq.client.AMQP.Queue.DeclareOk {
		val factory = com.rabbitmq.client.ConnectionFactory().apply {
			host = this@RabbitContainer.host
			port = amqpPort
			setUsername(adminUsername)
			setPassword(adminPassword)
		}
		factory.newConnection().use { connection ->
			connection.createChannel().use { channel -> return channel.queueDeclarePassive(queue) }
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
