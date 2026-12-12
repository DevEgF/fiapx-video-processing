package com.fiapx.video.infrastructure.messaging

import com.fiapx.video.application.OutboxRelay
import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.support.Eventually
import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.LogCapture
import com.fiapx.video.support.RepositoryRoot
import com.fiapx.video.support.TestJwt
import com.fiapx.video.support.TestInfrastructure
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * O outbox contra o PostgreSQL e o RabbitMQ reais (com a topologia canônica de `definitions.json`):
 * publicação confirmada, broker parado, dois relés ao mesmo tempo, mensagem sem rota e queda entre
 * publicar e marcar. O agendador está desligado; os testes chamam `publishPending()` diretamente.
 */
class OutboxRelayIT : IntegrationTest() {

	@Autowired
	private lateinit var relay: OutboxRelay

	@Autowired
	private lateinit var store: OutboxStore

	@Autowired
	private lateinit var publisher: OutboxPublisher

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val rabbitAdmin get() = TestInfrastructure.rabbit

	@BeforeEach
	fun cleanState() {
		// Linhas pendentes de outros testes não podem ser publicadas aqui, nem sobrar mensagem na fila.
		jdbc.sql("UPDATE outbox SET published_at = now() WHERE published_at IS NULL").update()
		rabbitAdmin.purge(QUEUE)
	}

	@AfterEach
	fun brokerIsBackUp() {
		// Se um teste falhou com o broker parado, os seguintes não podem herdar isso.
		runCatching { rabbitAdmin.startBroker() }
	}

	private fun seed(routingKey: String = "video.uploaded", payload: String = payloadFor(UUID.randomUUID()), createdAt: Instant = Instant.now()): UUID {
		val id = UUID.randomUUID()
		jdbc.sql("INSERT INTO outbox (id, routing_key, payload, created_at) VALUES (?, ?, ?::jsonb, ?)")
			.params(id, routingKey, payload, java.sql.Timestamp.from(createdAt))
			.update()
		return id
	}

	private fun payloadFor(videoId: UUID) = json.writeValueAsString(
		mapOf(
			"eventId" to UUID.randomUUID().toString(),
			"occurredAt" to "2026-11-23T14:05:12.481Z",
			"videoId" to videoId.toString(),
			"userId" to UUID.randomUUID().toString(),
			"userEmail" to "ana@fiapx.test",
			"originalFilename" to "aula.mp4",
			"storageKey" to "uploads/$videoId/source.mp4",
		),
	)

	private fun publishedAt(id: UUID): java.sql.Timestamp? =
		jdbc.sql("SELECT published_at FROM outbox WHERE id = ?").param(id).query(java.sql.Timestamp::class.java).optional().orElse(null)

	private fun pendingCount(): Int = jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Int::class.java).single()

	@Test
	fun `publishes the pending rows in creation order, with the message properties, and fills published_at`() {
		val first = seed(createdAt = Instant.now().minusSeconds(10))
		val second = seed(createdAt = Instant.now().minusSeconds(5))

		val published = relay.publishPending()

		assertEquals(2, published)
		assertNotNull(publishedAt(first))
		assertNotNull(publishedAt(second))
		val messages = rabbitAdmin.awaitMessages(QUEUE, 2)
		assertEquals(2, messages.size)
		assertEquals(listOf(first.toString(), second.toString()), messages.map { it["properties"]["message_id"].stringValue() })
		val properties = messages[0]["properties"]
		assertEquals("application/json", properties["content_type"].stringValue())
		assertEquals(2, properties["delivery_mode"].asInt())
		assertEquals("video.uploaded", messages[0]["routing_key"].stringValue())
		assertEquals("fiapx.video", messages[0]["exchange"].stringValue())
		val contract = json.readTree(RepositoryRoot.text("contracts/events/video.uploaded.json"))
		assertEquals(contract.propertyNames().toSet(), json.readTree(messages[0]["payload"].stringValue()).propertyNames().toSet())
	}

	@Test
	fun `rows already published are not published again and the batch size is respected`() {
		repeat(3) { seed() }

		assertEquals(2, relay.publishPending(2))
		assertEquals(1, pendingCount())
		assertEquals(1, relay.publishPending(2))
		assertEquals(0, relay.publishPending(2))

		assertEquals(3, rabbitAdmin.awaitMessages(QUEUE, 3).size)
	}

	@Test
	fun `with the broker down the row stays pending, nothing is thrown, and it is published when the broker is back`() {
		val id = seed()

		val whileDown = rabbitAdmin.withBrokerDown {
			LogCapture.capturing(OutboxRelay::class.java.name) { logs ->
				val count = relay.publishPending()
				assertTrue(logs.events.single().formattedMessage.contains(id.toString()))
				count
			}
		}

		assertEquals(0, whileDown)
		assertNull(publishedAt(id))
		var published = 0
		val deadline = System.currentTimeMillis() + 60_000
		while (published == 0 && System.currentTimeMillis() < deadline) {
			published = LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() }
			if (published == 0) Thread.sleep(500)
		}
		assertEquals(1, published, "o relé deveria publicar a linha depois da volta do broker")
		assertNotNull(publishedAt(id))
		val messages = rabbitAdmin.awaitMessages(QUEUE, 1)
		assertEquals(1, messages.size)
		assertEquals(id.toString(), messages.single()["properties"]["message_id"].stringValue())
	}

	@Test
	fun `an upload made while RabbitMQ is down is accepted with 202, and its event leaves once the broker is back`() {
		val token = TestJwt.token()

		val response = rabbitAdmin.withBrokerDown { upload(token, "aula.mp4", ByteArray(2048) { 1 }) }

		assertEquals(202, response.statusCode(), response.body())
		val videoId = bodyOf(response)["id"].stringValue()
		assertEquals(1, pendingCount(), "o evento do envio está pendente no outbox")
		var published = 0
		val deadline = System.currentTimeMillis() + 60_000
		while (published == 0 && System.currentTimeMillis() < deadline) {
			published = LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() }
			if (published == 0) Thread.sleep(500)
		}
		assertEquals(1, published)
		val messages = rabbitAdmin.awaitMessages(QUEUE, 1)
		assertEquals(1, messages.size)
		assertEquals(videoId, json.readTree(messages.single()["payload"].stringValue())["videoId"].stringValue())
		assertEquals(0, pendingCount())
	}

	@Test
	fun `a message without a route is returned by the broker and counts as a failure, the row stays pending`() {
		val id = seed(routingKey = "video.sem.rota")

		val (published, events) = LogCapture.capturing(OutboxRelay::class.java.name) { logs -> relay.publishPending() to logs.events }

		assertEquals(0, published)
		assertNull(publishedAt(id))
		assertTrue(events.single().formattedMessage.contains(id.toString()))
		assertTrue(events.single().formattedMessage.contains("video.sem.rota"))
		assertTrue(rabbitAdmin.drain(QUEUE).isEmpty())
	}

	@Test
	fun `a row that never finds a route does not block the rows behind it, and stays pending`() {
		val stuck = seed(routingKey = "video.sem.rota", createdAt = Instant.now().minusSeconds(10))
		val behind = seed(createdAt = Instant.now().minusSeconds(5))
		val last = seed(createdAt = Instant.now())

		val (published, events) = LogCapture.capturing(OutboxRelay::class.java.name) { logs -> relay.publishPending() to logs.events }

		assertEquals(2, published)
		assertNull(publishedAt(stuck), "a linha sem rota continua pendente")
		assertNotNull(publishedAt(behind))
		assertNotNull(publishedAt(last))
		assertEquals(1, pendingCount())
		assertEquals(1, events.size)
		assertTrue(events.single().formattedMessage.contains(stuck.toString()))
		val messages = rabbitAdmin.awaitMessages(QUEUE, 2)
		assertEquals(listOf(behind.toString(), last.toString()), messages.map { it["properties"]["message_id"].stringValue() })
		// A cada rodada a linha presa é tentada de novo e avisada de novo, sem impedir as outras.
		val again = seed()
		assertEquals(1, LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() })
		assertNotNull(publishedAt(again))
		assertNull(publishedAt(stuck))
	}

	@Test
	fun `a failed event goes out through the outbox to the notification queue and to the status queue`() {
		rabbitAdmin.purge("video.notification")
		val videoId = UUID.randomUUID()
		val id = seed(
			routingKey = "video.processing.failed",
			payload = json.writeValueAsString(
				mapOf(
					"eventId" to UUID.randomUUID().toString(), "occurredAt" to "2026-11-23T14:06:03.250Z", "videoId" to videoId.toString(),
					"userId" to UUID.randomUUID().toString(), "userEmail" to "ana@fiapx.test", "originalFilename" to "aula.mp4",
					"reason" to "tentativas de processamento esgotadas",
				),
			),
		)

		// O vídeo é desconhecido: o consumidor de video.status registra o aviso (capturado, para não sujar a saída).
		val statusWarnings = LogCapture.capturing(StatusEventsListener::class.java.name) { logs ->
			assertEquals(1, relay.publishPending())
			Eventually.await("o consumidor de video.status deveria receber o evento") { logs.events.isNotEmpty() }
			logs.events
		}

		assertTrue(statusWarnings.single().formattedMessage.contains(videoId.toString()))
		assertNotNull(publishedAt(id))
		val notification = rabbitAdmin.awaitMessages("video.notification", 1).single()
		assertEquals("video.processing.failed", notification["routing_key"].stringValue())
		assertEquals(id.toString(), notification["properties"]["message_id"].stringValue())
	}

	@Test
	fun `two relays at the same time never publish the same row`() {
		val ids = (1..4).map { seed() }
		val holding = CountDownLatch(1)
		val release = CountDownLatch(1)
		val blockingRelay = OutboxRelay(
			store,
			object : OutboxPublisher {
				override fun publish(entry: OutboxEntry) {
					holding.countDown()
					check(release.await(30, TimeUnit.SECONDS)) { "teste não liberou o primeiro relé" }
					publisher.publish(entry)
				}
			},
		)
		val executor = Executors.newSingleThreadExecutor()
		try {
			val first = executor.submit<Int> { blockingRelay.publishPending() }
			assertTrue(holding.await(30, TimeUnit.SECONDS), "o primeiro relé não chegou a publicar")

			// O primeiro relé já travou o lote (FOR UPDATE) e está no meio da publicação.
			val second = relay.publishPending()
			release.countDown()
			val firstCount = first.get(60, TimeUnit.SECONDS)

			assertEquals(0, second, "linhas travadas pelo outro relé devem ser puladas")
			assertEquals(4, firstCount)
			val messages = rabbitAdmin.awaitMessages(QUEUE, 4)
			assertEquals(ids.map { it.toString() }.toSet(), messages.map { it["properties"]["message_id"].stringValue() }.toSet())
			assertEquals(4, messages.size, "nenhuma linha publicada duas vezes")
		} finally {
			release.countDown()
			executor.shutdownNow()
		}
	}

	@Test
	fun `a crash between publishing and marking the row leaves it pending, so it is published again (duplicate, never loss)`() {
		val id = seed()

		assertThrows<IllegalStateException> {
			store.relayPending(10) { entry ->
				publisher.publish(entry)
				throw IllegalStateException("queda antes de gravar published_at")
			}
		}

		assertNull(publishedAt(id))
		assertEquals(1, rabbitAdmin.awaitMessages(QUEUE, 1).size)
		assertEquals(1, relay.publishPending())
		assertNotNull(publishedAt(id))
		val again = rabbitAdmin.awaitMessages(QUEUE, 1)
		assertEquals(id.toString(), again.single()["properties"]["message_id"].stringValue())
	}

	@Test
	fun `with nothing pending the relay publishes nothing`() {
		assertEquals(0, relay.publishPending())
	}

	private companion object {
		const val QUEUE = "video.process"
	}
}
