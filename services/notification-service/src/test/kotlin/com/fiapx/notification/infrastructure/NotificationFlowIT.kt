package com.fiapx.notification.infrastructure

import com.fiapx.notification.application.NotifyFailureUseCase
import com.fiapx.notification.infrastructure.messaging.ConsumerErrorHandler
import com.fiapx.notification.infrastructure.persistence.JdbcNotificationRepository
import com.fiapx.notification.infrastructure.messaging.FailureNotificationListener
import com.fiapx.notification.infrastructure.messaging.MessageRetry
import com.fiapx.notification.support.Eventually
import com.fiapx.notification.support.IntegrationTest
import com.fiapx.notification.support.LogCapture
import com.fiapx.notification.support.TestEvents
import com.fiapx.notification.support.TestHooks
import com.fiapx.notification.support.TestInfrastructure
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mail.MailAuthenticationException
import org.springframework.mail.MailSendException
import java.net.ConnectException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * O fluxo inteiro, com PostgreSQL, RabbitMQ (topologia canônica) e SMTP reais: o evento entra pela exchange `fiapx.video`,
 * é roteado pela fila `video.notification` e sai como e-mail no servidor SMTP do teste.
 */
class NotificationFlowIT : IntegrationTest() {

	@Autowired
	private lateinit var jdbc: JdbcClient

	private val rabbit get() = TestInfrastructure.rabbit
	private val smtp get() = TestInfrastructure.smtp
	private val retryLogger = MessageRetry::class.java.name
	private val listenerLogger = FailureNotificationListener::class.java.name
	private val useCaseLogger = NotifyFailureUseCase::class.java.name
	private val repositoryLogger = JdbcNotificationRepository::class.java.name
	/** Avisos esperados do driver e do gerenciador de transação quando a sessão é derrubada de propósito. */
	private val connectionLoggers = arrayOf("com.zaxxer.hikari.pool.ProxyConnection", "org.springframework.jdbc.support.JdbcTransactionManager")
	private val errorHandlerLogger = ConsumerErrorHandler::class.java.name

	@BeforeEach
	fun cleanQueues() {
		rabbit.purge("video.notification")
		rabbit.purge("video.notification.dlq")
	}

	@AfterEach
	fun resetHooks() = TestHooks.reset()

	private fun publish(payload: String) = check(rabbit.publish("fiapx.video", "video.processing.failed", payload)) { "nenhuma fila recebeu o evento" }

	private fun rows(videoId: UUID) = jdbc.sql("SELECT status, recipient, sent_at FROM notifications WHERE video_id = ?")
		.param(videoId).query { rs, _ -> Triple(rs.getString("status"), rs.getString("recipient"), rs.getTimestamp("sent_at")) }.list()

	private fun awaitNoReadyMessages() = Eventually.await("a fila video.notification não esvaziou") { rabbit.depth("video.notification") == 0 }

	@Test
	fun `a failure event on the queue becomes one e-mail with the recipient, subject and body, and one SENT row`() {
		val event = TestEvents.failed(originalFilename = "aula-final.mp4", reason = "O arquivo enviado não é um vídeo válido ou está corrompido.")

		publish(TestEvents.payload(event))

		val received = smtp.await(event.userEmail).single()
		assertEquals("Falha ao processar o vídeo aula-final.mp4", received.subject)
		assertEquals(event.userEmail, received.allRecipients.single().toString())
		assertEquals("nao-responda@fiapx.local", received.from.single().toString())
		val body = received.content.toString()
		assertTrue("aula-final.mp4" in body)
		assertTrue("O arquivo enviado não é um vídeo válido ou está corrompido." in body)
		assertTrue("23/11/2026 11:06" in body)
		Eventually.await("a linha SENT não apareceu") { rows(event.videoId).isNotEmpty() }
		val row = rows(event.videoId).single()
		assertEquals("SENT", row.first)
		assertEquals(event.userEmail, row.second)
		assertTrue(row.third != null)
		awaitNoReadyMessages()
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}

	@Test
	fun `a file name that tries to create headers still produces one ordinary e-mail`() {
		val event = TestEvents.failed(originalFilename = "x.mp4\r\nBcc: intruso@fiapx.test\r\n\r\nconteudo falso")

		publish(TestEvents.payload(event))

		val received = smtp.await(event.userEmail).single()
		assertNull(received.getHeader("Bcc"))
		assertEquals(1, received.getHeader("Subject").size)
		assertEquals(1, received.allRecipients.size)
	}

	@Test
	fun `the same event twice produces one e-mail`() {
		val event = TestEvents.failed()
		val payload = TestEvents.payload(event)

		val duplicates = LogCapture.capturing(useCaseLogger) { logs ->
			publish(payload)
			publish(payload)
			Eventually.await("as duas entregas não foram tratadas") { logs.events.size == 2 }
			logs.events.map { it.formattedMessage.substringBefore(' ') }
		}

		assertEquals(listOf("notification.duplicate", "notification.sent"), duplicates.sorted())
		assertEquals(1, smtp.await(event.userEmail).size)
		assertEquals(1, rows(event.videoId).size)
		awaitNoReadyMessages()
	}

	@Test
	fun `two different events for the same video, from the worker and from the video service, produce one e-mail`() {
		val videoId = UUID.randomUUID()
		val email = TestEvents.failed().userEmail
		val fromWorker = TestEvents.failed(videoId = videoId, userEmail = email, reason = "O arquivo enviado não é um vídeo válido ou está corrompido.")
		val fromVideoService = TestEvents.failed(videoId = videoId, userEmail = email, reason = "tentativas de processamento esgotadas")

		LogCapture.capturing(useCaseLogger) { logs ->
			publish(TestEvents.payload(fromWorker))
			publish(TestEvents.payload(fromVideoService))
			Eventually.await("os dois eventos não foram tratados") { logs.events.size == 2 }
		}

		assertEquals(1, smtp.await(email).size)
		assertEquals(1, rows(videoId).size)
	}

	@Test
	fun `two deliveries of the same video handled at the same time produce one e-mail, proven with a lock`() {
		val event = TestEvents.failed()
		val insideSend = CountDownLatch(1)
		val release = CountDownLatch(1)
		TestHooks.beforeSend.set {
			insideSend.countDown()
			check(release.await(60, TimeUnit.SECONDS)) { "o teste não liberou o envio" }
		}

		LogCapture.capturing(useCaseLogger) { logs ->
			publish(TestEvents.payload(event))
			assertTrue(insideSend.await(30, TimeUnit.SECONDS), "a primeira entrega não chegou ao envio")
			// A primeira entrega está dentro da transação, parada no envio, com a linha inserida e não confirmada. A segunda
			// entrega (outro evento do mesmo vídeo, outro consumidor) tem de ficar esperando a trava da chave única.
			publish(TestEvents.payload(event.copy(eventId = UUID.randomUUID(), reason = "tentativas de processamento esgotadas")))
			Eventually.await("a segunda entrega não ficou esperando a trava da primeira") {
				jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%INSERT INTO notifications%'")
					.query(Long::class.java).single() >= 1
			}
			assertEquals(0, smtp.receivedBy(event.userEmail).size)
			assertEquals(0, logs.events.size)
			release.countDown()
			Eventually.await("as duas entregas não terminaram") { logs.events.size == 2 }
		}

		assertEquals(1, smtp.await(event.userEmail).size)
		assertEquals(1, TestHooks.attempts.count { it == event.userEmail })
		assertEquals(1, rows(event.videoId).size)
	}

	@Test
	fun `with the mail server stopped the message ends in the DLQ after exactly 3 deliveries, with no e-mail and no row`() {
		val event = TestEvents.failed()
		val logs = LogCapture.capturing(retryLogger, listenerLogger, useCaseLogger, errorHandlerLogger) { capture ->
			smtp.stop()
			try {
				publish(TestEvents.payload(event))
				val dead = rabbit.awaitMessages("video.notification.dlq", 1)
				assertEquals(1, dead.size)
				val death = dead.single()["properties"]["headers"]["x-death"][0]
				assertEquals("video.notification", death["queue"].stringValue())
				assertEquals("delivery_limit", death["reason"].stringValue())
				assertEquals(event.videoId.toString(), json.readTree(dead.single()["payload"].stringValue())["videoId"].stringValue())
			} finally {
				smtp.start()
			}
			capture.events
		}

		// Cada entrega faz 3 tentativas locais (2 `retry` e 1 `requeued`): 3 entregas no total, nem uma a mais.
		assertEquals(3, logs.count { it.formattedMessage.startsWith("message.requeued") })
		assertEquals(6, logs.count { it.formattedMessage.startsWith("message.retry") })
		assertEquals(9, TestHooks.attempts.count { it == event.userEmail })
		assertTrue(logs.none { it.level.toString() == "ERROR" })
		assertEquals(0, smtp.receivedBy(event.userEmail).size)
		assertTrue(rows(event.videoId).isEmpty())
		assertEquals(0, rabbit.depth("video.notification"))
	}

	@Test
	fun `a mail server that fails once and comes back produces one e-mail and one row`() {
		val event = TestEvents.failed()
		TestHooks.failure.set { MailSendException("Mail server connection failed", ConnectException("Connection refused")) }
		TestHooks.failures.set(1)

		val logs = LogCapture.capturing(retryLogger) { capture ->
			publish(TestEvents.payload(event))
			assertEquals(1, smtp.await(event.userEmail).size)
			capture.events
		}

		assertEquals(1, logs.count { it.formattedMessage.startsWith("message.retry") })
		assertEquals(2, TestHooks.attempts.count { it == event.userEmail })
		Eventually.await("a linha SENT não apareceu") { rows(event.videoId).size == 1 }
		awaitNoReadyMessages()
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}

	@Test
	fun `a failure that retrying does not fix goes to the DLQ at the first delivery, with an error and no row`() {
		val event = TestEvents.failed()
		TestHooks.failure.set { MailAuthenticationException("credenciais recusadas") }
		TestHooks.failures.set(5)

		val logs = LogCapture.capturing(retryLogger) { capture ->
			publish(TestEvents.payload(event))
			assertEquals(1, rabbit.awaitMessages("video.notification.dlq", 1).size)
			capture.events
		}

		val failed = logs.single { it.formattedMessage.startsWith("message.failed") }
		assertEquals("ERROR", failed.level.toString())
		assertEquals(1, TestHooks.attempts.count { it == event.userEmail })
		assertEquals(0, smtp.receivedBy(event.userEmail).size)
		assertTrue(rows(event.videoId).isEmpty())
	}

	@Test
	fun `a malformed message goes to the DLQ at the first delivery and never loops`() {
		val good = TestEvents.failed()
		val malformed = listOf(
			"isto não é json",
			TestEvents.payload(good).replace("\"videoId\"", "\"outro\""),
			TestEvents.payload(good.copy(videoId = UUID.randomUUID())).replace(Regex("\"videoId\":\"[^\"]+\""), "\"videoId\":\"1-2-3-4-5\""),
			TestEvents.payload(good.copy(userEmail = "a@fiapx.test,b@fiapx.test")),
		)

		val logs = LogCapture.capturing(retryLogger, listenerLogger, errorHandlerLogger) { capture ->
			malformed.forEach(::publish)
			assertEquals(malformed.size, rabbit.awaitMessages("video.notification.dlq", malformed.size).size)
			capture.events
		}

		assertEquals(malformed.size, logs.count { it.formattedMessage.startsWith("notification.malformed") })
		assertTrue(logs.none { it.formattedMessage.startsWith("message.") || it.formattedMessage == "consumer.unexpected" })
		assertTrue(TestHooks.attempts.isEmpty())
		assertEquals(0, rabbit.depth("video.notification"))
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}

	/**
	 * Uma conexão própria do teste, fora do pool e fora da transação do envio (o hook roda na thread do consumidor, e o
	 * `jdbc` da aplicação entraria na mesma transação).
	 */
	private fun <T> onOtherConnection(block: (java.sql.Connection) -> T): T = TestInfrastructure.postgres.let {
		java.sql.DriverManager.getConnection(it.jdbcUrl, it.username, it.password).use(block)
	}

	/** Derruba a sessão do PostgreSQL que está com a transação do envio aberta: o commit falha de verdade. */
	private fun killTransactionSession() = onOtherConnection { connection ->
		val killed = mutableListOf<Boolean>()
		connection.createStatement().executeQuery(
			"""
			SELECT pg_terminate_backend(pid) FROM pg_stat_activity
			WHERE datname = current_database() AND pid <> pg_backend_pid() AND state = 'idle in transaction'
			  AND query ILIKE '%INSERT INTO notifications%'
			""",
		).use { while (it.next()) killed += it.getBoolean(1) }
		check(killed == listOf(true)) { "esperava derrubar exatamente a sessão do envio: $killed" }
	}

	@Test
	fun `when the commit fails after the e-mail was sent there is no second e-mail, the row is recorded and the message is acknowledged`() {
		val event = TestEvents.failed()
		TestHooks.afterSend.set(::killTransactionSession)

		val logs = LogCapture.capturing(useCaseLogger, retryLogger, repositoryLogger, *connectionLoggers) { capture ->
			publish(TestEvents.payload(event))
			Eventually.await("o tratamento da mensagem não terminou") { capture.events.any { it.formattedMessage.startsWith("notification.sent") } }
			// Depois do primeiro desfecho, dá tempo de uma repetição indevida aparecer (a espera local é zero nos testes).
			Eventually.await("a fila não esvaziou") { rabbit.depth("video.notification") == 0 }
			capture.events
		}

		assertEquals(1, logs.count { it.formattedMessage.startsWith("notification.commit-failed") && it.level.toString() == "WARN" })
		assertTrue(logs.none { it.formattedMessage.startsWith("message.") })

		assertEquals(1, smtp.await(event.userEmail).size)
		assertEquals(1, TestHooks.attempts.count { it == event.userEmail })
		assertEquals(1, rows(event.videoId).size)
		awaitNoReadyMessages()
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}

	@Test
	fun `when not even the later recording works there is still one e-mail, an error with the video id and the message is acknowledged`() {
		val event = TestEvents.failed()
		TestHooks.afterSend.set {
			killTransactionSession()
			onOtherConnection { it.createStatement().execute("ALTER TABLE notifications RENAME TO notifications_fora") }
		}

		try {
			val logs = LogCapture.capturing(useCaseLogger, repositoryLogger, retryLogger, *connectionLoggers) { capture ->
				publish(TestEvents.payload(event))
				Eventually.await("a falha de gravação não foi registrada") {
					capture.events.any { it.formattedMessage.startsWith("notification.sent-unrecorded") }
				}
				awaitNoReadyMessages()
				capture.events
			}
			val error = logs.single { it.formattedMessage.startsWith("notification.sent-unrecorded") }
			assertEquals("ERROR", error.level.toString())
			assertTrue(event.videoId.toString() in error.formattedMessage)
			assertTrue(event.userEmail !in error.formattedMessage)
		} finally {
			jdbc.sql("ALTER TABLE IF EXISTS notifications_fora RENAME TO notifications").update()
		}

		assertEquals(1, smtp.await(event.userEmail).size)
		assertEquals(1, TestHooks.attempts.count { it == event.userEmail })
		assertTrue(rows(event.videoId).isEmpty())
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}

	@Test
	fun `an unexpected exception that escapes the consumer is logged by the container error handler and the message goes to the DLQ without looping`() {
		val event = TestEvents.failed()
		TestHooks.parseFailure.set(IllegalStateException("defeito simulado"))

		val logs = LogCapture.capturing(errorHandlerLogger, retryLogger) { capture ->
			publish(TestEvents.payload(event))
			assertEquals(1, rabbit.awaitMessages("video.notification.dlq", 1).size)
			capture.events
		}

		val unexpected = logs.single { it.formattedMessage == "consumer.unexpected" }
		assertEquals("ERROR", unexpected.level.toString())
		assertTrue(unexpected.throwableProxy != null)
		assertTrue(TestHooks.attempts.isEmpty())
		assertEquals(0, rabbit.depth("video.notification"))
		assertEquals(0, rabbit.depth("video.notification.dlq"))
	}
}
