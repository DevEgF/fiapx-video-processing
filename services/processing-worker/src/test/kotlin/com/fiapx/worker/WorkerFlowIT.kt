package com.fiapx.worker

import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.VideoUploaded
import com.fiapx.worker.support.IntegrationTest
import com.fiapx.worker.support.LogCapture
import com.fiapx.worker.support.TestInfrastructure
import com.fiapx.worker.support.TestVideos
import com.fiapx.worker.support.WorkerHooks
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import software.amazon.awssdk.core.sync.RequestBody
import software.amazon.awssdk.services.s3.model.GetObjectRequest
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request
import software.amazon.awssdk.services.s3.model.PutObjectRequest
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * O worker inteiro contra o RabbitMQ (topologia canônica) e o SeaweedFS reais e o ffmpeg real. O broker, o contêiner
 * de escuta, o armazenamento e o ffmpeg são os de verdade; só o extrator e o armazenamento ganham pontos de observação
 * ([WorkerHooks]) que repassam tudo ao objeto real, e que injetam falha quando o teste manda.
 */
class WorkerFlowIT : IntegrationTest() {

	@Autowired
	private lateinit var hooks: WorkerHooks

	@Autowired
	private lateinit var registry: org.springframework.amqp.rabbit.listener.RabbitListenerEndpointRegistry

	private val rabbit get() = TestInfrastructure.rabbit
	private val json = JsonMapper.builder().build()

	/** Registros do worker, do Spring AMQP e do cliente RabbitMQ: esperados ou não, nenhum vai para a saída dos testes. */
	private lateinit var logs: LogCapture

	/** O que o teste mudou e precisa desfazer no fim, mesmo quando a asserção falha. */
	private val undo = mutableListOf<() -> Unit>()

	@BeforeEach
	fun cleanState() {
		logs = LogCapture.open("com.fiapx.worker", "org.springframework.amqp", "com.rabbitmq")
		hooks.reset()
		listOf(PROCESS, DLQ, STATUS, NOTIFICATION).forEach { rabbit.purge(it) }
	}

	@AfterEach
	fun releaseLogs() {
		hooks.beforeExtract = null
		undo.forEach { it() }
		undo.clear()
		logs.close()
	}

	private fun problems() = logs.events.filter { it.level.toString() in setOf("WARN", "ERROR") }

	/** O primeiro registro de `x-death` da mensagem que chegou à fila de mensagens mortas. */
	private fun JsonNode.death(): JsonNode = this["properties"]["headers"]["x-death"][0]

	private fun putSource(content: ByteArray, key: String): Unit =
		s3.putObject(PutObjectRequest.builder().bucket(TestInfrastructure.BUCKET).key(key).build(), RequestBody.fromBytes(content)).let { }

	private fun givenVideo(content: ByteArray = SAMPLE, filename: String = "aula.mp4"): VideoUploaded {
		val event = TestVideos.uploaded(filename = filename)
		putSource(content, event.storageKey)
		return event
	}

	private fun publish(event: VideoUploaded) = rabbit.publish("video.uploaded", TestVideos.uploadedJson(event), event.eventId.toString())

	private fun JsonNode.event(): JsonNode = json.readTree(this["payload"].stringValue())

	private fun JsonNode.routingKey(): String = this["routing_key"].stringValue()

	private fun zipEntries(key: String): List<String> =
		s3.getObject(GetObjectRequest.builder().bucket(TestInfrastructure.BUCKET).key(key).build()).use { stream ->
			ZipInputStream(stream).use { zip -> generateSequence { zip.nextEntry?.name }.toList() }
		}

	private fun outputCount(videoId: UUID): Int =
		s3.listObjectsV2(ListObjectsV2Request.builder().bucket(TestInfrastructure.BUCKET).prefix("outputs/$videoId/").build()).contents().size

	@Test
	fun `a message in video process produces the zip in the bucket and started then completed in video status`() {
		val event = givenVideo()

		publish(event)

		val messages = rabbit.awaitMessages(STATUS, 2)
		assertEquals(listOf("video.processing.started", "video.processing.completed"), messages.map { it.routingKey() })
		val completed = messages[1].event()
		assertEquals(event.videoId.toString(), completed["videoId"].stringValue())
		assertEquals(3, completed["frameCount"].asInt())
		assertEquals("outputs/${event.videoId}/frames.zip", completed["zipKey"].stringValue())
		assertEquals(event.userEmail, completed["userEmail"].stringValue())
		assertEquals(event.originalFilename, completed["originalFilename"].stringValue())
		assertTrue(completed["zipSizeBytes"].asLong() > 0)
		assertEquals(listOf("frame_0001.png", "frame_0002.png", "frame_0003.png"), zipEntries("outputs/${event.videoId}/frames.zip"))
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
		assertEquals(emptyList(), rabbit.drain(NOTIFICATION))
		assertWorkDirEmpty()
		assertEquals(emptyList(), problems().map { it.formattedMessage }, "o caminho feliz não registra aviso nem erro")
	}

	@Test
	fun `a text file named like a video publishes failed to status and notification, and nothing is dead-lettered`() {
		val event = givenVideo("isto não é um vídeo\n".repeat(100).toByteArray(), filename = "falso.mp4")

		publish(event)

		val failed = rabbit.awaitMessages(NOTIFICATION, 1)
		assertEquals(listOf("video.processing.failed"), failed.map { it.routingKey() })
		val payload = failed.single().event()
		assertEquals(event.videoId.toString(), payload["videoId"].stringValue())
		assertEquals(event.userEmail, payload["userEmail"].stringValue())
		assertEquals("falso.mp4", payload["originalFilename"].stringValue())
		val reason = payload["reason"].stringValue()
		assertTrue(reason.isNotBlank() && reason.length <= 500 && !reason.contains("/"), reason)
		val status = rabbit.awaitMessages(STATUS, 2)
		assertEquals(listOf("video.processing.started", "video.processing.failed"), status.map { it.routingKey() })
		assertEquals(reason, status[1].event()["reason"].stringValue())
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
		assertEquals(0, outputCount(event.videoId))
		assertWorkDirEmpty()
	}

	@Test
	fun `a source object that does not exist publishes failed and the message is acknowledged`() {
		val event = TestVideos.uploaded()

		publish(event)

		val status = rabbit.awaitMessages(STATUS, 2)
		assertEquals(listOf("video.processing.started", "video.processing.failed"), status.map { it.routingKey() })
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
	}

	@Test
	fun `a failure that always repeats ends in the dead letter queue after exactly 3 deliveries, with no failed event`() {
		val event = givenVideo()
		hooks.downloadFailure = { StorageUnavailableException(java.io.IOException("armazenamento fora do ar")) }

		publish(event)

		val dead = rabbit.awaitMessages(DLQ, 1)
		assertEquals(1, dead.size)
		val message = dead.single()
		assertEquals(event.videoId.toString(), message.event()["videoId"].stringValue())
		assertEquals(event.eventId.toString(), message["properties"]["message_id"].stringValue())
		assertEquals("video.process", message.death()["queue"].stringValue())
		assertEquals("delivery_limit", message.death()["reason"].stringValue())
		assertEquals(listOf("video.uploaded"), message.death()["routing-keys"].toList().map { it.stringValue() })

		// 3 entregas, cada uma com 3 tentativas locais de download; um started por entrega.
		assertEquals(9, hooks.downloadAttempts.get())
		val status = rabbit.awaitMessages(STATUS, 3)
		assertEquals(List(3) { "video.processing.started" }, status.map { it.routingKey() })
		assertEquals(emptyList(), rabbit.drain(STATUS))
		assertEquals(emptyList(), rabbit.drain(NOTIFICATION))
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertWorkDirEmpty()
	}

	@Test
	fun `a malformed message goes to the dead letter queue on the first delivery, without being processed`() {
		rabbit.publish("video.uploaded", "{isto não é json")

		val dead = rabbit.awaitMessages(DLQ, 1)
		assertEquals(1, dead.size)
		assertEquals("{isto não é json", dead.single()["payload"].stringValue())
		assertEquals("rejected", dead.single().death()["reason"].stringValue())
		assertEquals(1, dead.single().death()["count"].asInt())

		assertEquals(0, hooks.extractions.get())
		assertEquals(0, hooks.downloadAttempts.get())
		assertEquals(emptyList(), rabbit.drain(STATUS))
		assertTrue(rabbit.awaitEmpty(PROCESS))
	}

	@Test
	fun `a message with a videoId that is not a UUID or a missing field is dead-lettered at once`() {
		val valid = TestVideos.uploadedJson(TestVideos.uploaded())
		rabbit.publish("video.uploaded", valid.replace(Regex("\"videoId\":\"[^\"]+\""), "\"videoId\":\"123\""))
		rabbit.publish("video.uploaded", valid.replace(Regex("\"storageKey\":\"[^\"]+\",?"), ""))

		assertEquals(2, rabbit.awaitMessages(DLQ, 2).size)

		assertEquals(0, hooks.downloadAttempts.get())
	}

	@Test
	fun `two messages at the same time run two extractions at the same time`() {
		val first = givenVideo()
		val second = givenVideo()
		// As duas extrações só passam se as duas estiverem dentro ao mesmo tempo; sozinha, a primeira estoura o prazo.
		val barrier = CyclicBarrier(2)
		hooks.beforeExtract = { barrier.await(40, TimeUnit.SECONDS) }

		publish(first)
		publish(second)

		val messages = rabbit.awaitMessages(STATUS, 4)
		val completed = messages.filter { it.routingKey() == "video.processing.completed" }.map { it.event()["videoId"].stringValue() }
		assertEquals(setOf(first.videoId.toString(), second.videoId.toString()), completed.toSet())
		assertEquals(2, hooks.maxConcurrentExtractions)
		assertEquals(2, hooks.extractions.get())
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
	}

	@Test
	fun `the same message twice leaves a single object and publishes two completed`() {
		val event = givenVideo()

		publish(event)
		publish(event)

		val messages = rabbit.awaitMessages(STATUS, 4)
		assertEquals(2, messages.count { it.routingKey() == "video.processing.completed" })
		assertEquals(2, messages.count { it.routingKey() == "video.processing.started" })
		assertEquals(1, outputCount(event.videoId))
		assertEquals(listOf("frame_0001.png", "frame_0002.png", "frame_0003.png"), zipEntries("outputs/${event.videoId}/frames.zip"))
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
		assertWorkDirEmpty()
	}

	@Test
	fun `a worker that dies in the middle of processing has its message redelivered and another run finishes it`() {
		val event = givenVideo()
		val entered = CountDownLatch(1)
		val release = CountDownLatch(1)
		val first = java.util.concurrent.atomic.AtomicBoolean(true)
		// O "worker morto" é solto no fim de qualquer jeito: preso, ele deixaria a pasta dele para o teste seguinte.
		undo += { release.countDown() }
		hooks.beforeExtract = {
			if (first.getAndSet(false)) {
				entered.countDown()
				release.await(60, TimeUnit.SECONDS)
				// O "worker morto" acorda depois de a mensagem já ter sido concluída por outro: nada do que ele faz vale.
				throw IllegalStateException("worker encerrado")
			}
		}

		publish(event)
		assertTrue(entered.await(60, TimeUnit.SECONDS), "a primeira extração não começou")

		// O que o broker vê quando o processo do worker morre: as conexões caem com a mensagem sem confirmação.
		rabbit.closeConnections()

		val messages = rabbit.awaitMessages(STATUS, 3)
		assertTrue(messages.any { it.routingKey() == "video.processing.completed" }, messages.map { it.routingKey() }.toString())
		assertEquals(2, messages.count { it.routingKey() == "video.processing.started" })
		// Segunda entrega, a primeira abandonada com a conexão fechada.
		assertEquals(2, hooks.extractions.get())
		// O broker conta a entrega abandonada pela queda da conexão (medido em RabbitMQ 4.2.9), então um vídeo que mata o
		// worker toda vez não reentrega para sempre. A contagem exata não é garantida: com 2 consumidores na mesma
		// conexão, a quorum queue às vezes devolve a mensagem, a entrega ao segundo canal ainda não removido e a devolve
		// de novo (contagem 2 para uma só mensagem abandonada). Garantido: a primeira entrega é 0 e a segunda, a única
		// recebida depois da queda, é de pelo menos 1; se a entrega abandonada não fosse contada, seria 0 e falharia.
		val deliveries = logs.events.map { it.formattedMessage }.filter { it.startsWith("processing.received") }
			.map { it.substringAfterLast("deliveryCount=").toInt() }
		assertEquals(2, deliveries.size, deliveries.toString())
		assertEquals(0, deliveries[0])
		assertTrue(deliveries[1] in 1..2, "a entrega abandonada não foi contada: $deliveries")
		assertEquals(emptyList(), rabbit.drain(DLQ))
		release.countDown()
		assertTrue(rabbit.awaitEmpty(PROCESS, 60_000))

		assertEquals(1, outputCount(event.videoId))
	}

	@Test
	fun `stopping the listener waits for the job in flight, which completes and is acknowledged instead of redelivered`() {
		val event = givenVideo()
		val entered = CountDownLatch(1)
		val first = java.util.concurrent.atomic.AtomicBoolean(true)
		// Mais que os 5 s padrão do Spring AMQP: sem a espera configurada a mensagem seria abandonada e reentregue.
		hooks.beforeExtract = {
			if (first.getAndSet(false)) {
				entered.countDown()
				Thread.sleep(8_000)
			}
		}

		publish(event)
		assertTrue(entered.await(60, TimeUnit.SECONDS))
		try {
			val stopper = Thread { registry.listenerContainers.forEach { it.stop() } }.also { it.start() }
			stopper.join(60_000)
			assertFalse(stopper.isAlive, "o contêiner não terminou de parar")
		} finally {
			registry.listenerContainers.forEach { it.start() }
		}

		val messages = rabbit.awaitMessages(STATUS, 2)
		assertEquals(listOf("video.processing.started", "video.processing.completed"), messages.map { it.routingKey() })
		assertEquals(1, hooks.extractions.get(), "a mensagem não foi reentregue")
		assertTrue(rabbit.awaitEmpty(PROCESS))
		assertEquals(emptyList(), rabbit.drain(DLQ))
		assertEquals(1, outputCount(event.videoId))
	}

	@Test
	fun `a working folder left by a killed run was removed when the worker started`() {
		assertFalse(Files.exists(staleFolder), "a pasta abandonada continua lá")
	}

	private fun assertWorkDirEmpty() {
		// A pasta é apagada em `finally`, antes de o método do ouvinte retornar; mas o teste pode chegar aqui antes disso.
		val deadline = System.nanoTime() + 10_000_000_000L
		while (System.nanoTime() < deadline && Files.list(workDir).use { it.count() } > 0) Thread.sleep(100)
		assertFalse(Files.list(workDir).use { it.findAny().isPresent }, "pasta de trabalho sobrou")
	}

	private companion object {
		const val PROCESS = "video.process"
		const val DLQ = "video.process.dlq"
		const val STATUS = "video.status"
		const val NOTIFICATION = "video.notification"

		val SAMPLE: ByteArray by lazy { TestVideos.sampleBytes(3) }
	}
}
