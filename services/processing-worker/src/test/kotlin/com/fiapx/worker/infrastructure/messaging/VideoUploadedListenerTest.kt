package com.fiapx.worker.infrastructure.messaging

import com.fiapx.worker.application.ProcessVideoUseCase
import com.fiapx.worker.application.ZipArchiver
import com.fiapx.worker.domain.RetryableProcessingException
import com.fiapx.worker.support.CallLog
import com.fiapx.worker.support.FakeFrameExtractor
import com.fiapx.worker.support.InMemoryObjectStorage
import com.fiapx.worker.support.LogCapture
import com.fiapx.worker.support.MutableClock
import com.fiapx.worker.support.RecordingPublisher
import com.fiapx.worker.support.TestVideos
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.springframework.amqp.AmqpRejectAndDontRequeueException
import org.springframework.amqp.core.Message
import org.springframework.amqp.core.MessageBuilder
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * O que o ouvinte devolve ao contêiner decide o destino da mensagem: retorno normal confirma; mensagem malformada
 * é rejeitada sem voltar à fila; falha repetível propaga e a mensagem volta (o contêiner trata as duas exceções).
 */
class VideoUploadedListenerTest {

	@TempDir
	lateinit var workRoot: Path

	private val json = JsonMapper.builder().build()
	private val storage = InMemoryObjectStorage()
	private val publisher = RecordingPublisher()

	private fun listener() = VideoUploadedListener(
		VideoUploadedParser(json),
		ProcessVideoUseCase(storage, FakeFrameExtractor(), ZipArchiver(), publisher, MutableClock(), workRoot, emptyList()),
	)

	private fun message(body: String): Message = MessageBuilder.withBody(body.toByteArray()).build()

	@Test
	fun `a valid event is processed and the call returns normally`() {
		val event = TestVideos.uploaded().also { storage.objects[it.storageKey] = ByteArray(8) }

		listener().onMessage(message(TestVideos.uploadedJson(event)))

		assertEquals(2, publisher.events.size)
	}

	@Test
	fun `a malformed message is rejected without requeue, logged without its content, and nothing is processed`() {
		LogCapture.capturing(VideoUploadedListener::class.java.name) { logs ->
			val failure = assertThrows<AmqpRejectAndDontRequeueException> { listener().onMessage(message("segredo{nao json")) }

			assertTrue(publisher.events.isEmpty())
			assertEquals(0, storage.downloadAttempts)
			val warning = logs.events.single()
			assertEquals("WARN", warning.level.toString())
			assertTrue(!warning.formattedMessage.contains("segredo"))
			assertTrue(failure.message!!.isNotBlank())
		}
	}

	@Test
	fun `a retryable failure propagates so the message goes back to the queue`() {
		val event = TestVideos.uploaded().also { storage.objects[it.storageKey] = ByteArray(8) }
		publisher.failWhen = { com.fiapx.worker.domain.PublishFailedException("sem confirmação") }

		assertThrows<RetryableProcessingException> { listener().onMessage(message(TestVideos.uploadedJson(event))) }
	}
}
