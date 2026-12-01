package com.fiapx.worker.application

import com.fiapx.worker.domain.InvalidVideoException
import com.fiapx.worker.domain.ProcessingCompleted
import com.fiapx.worker.domain.ProcessingFailed
import com.fiapx.worker.domain.ProcessingStarted
import com.fiapx.worker.domain.ProcessingTimeoutException
import com.fiapx.worker.domain.PublishFailedException
import com.fiapx.worker.domain.RetryableProcessingException
import com.fiapx.worker.support.CallLog
import com.fiapx.worker.support.FakeFrameExtractor
import com.fiapx.worker.support.InMemoryObjectStorage
import com.fiapx.worker.support.LogCapture
import com.fiapx.worker.support.MutableClock
import com.fiapx.worker.support.RecordingPublisher
import com.fiapx.worker.support.TestVideos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.ZipInputStream
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProcessVideoUseCaseTest {

	@TempDir
	lateinit var workRoot: Path

	private lateinit var logs: LogCapture

	@BeforeEach
	fun captureLogs() {
		// Os avisos e o erro registrados de propósito não vão para a saída dos testes.
		logs = LogCapture.open(ProcessVideoUseCase::class.java.name)
	}

	@AfterEach
	fun releaseLogs() = logs.close()

	private val log = CallLog()
	private val storage = InMemoryObjectStorage(log)
	private val extractor = FakeFrameExtractor(frames = 3, log = log)
	private val publisher = RecordingPublisher(log)
	private val clock = MutableClock()
	private val sleeps = mutableListOf<Duration>()

	private fun useCase() = ProcessVideoUseCase(
		storage, extractor, ZipArchiver(), publisher, clock, workRoot,
		retryDelays = listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)),
		sleeper = { sleeps += it },
	)

	private fun givenSource() = TestVideos.uploaded().also { storage.objects[it.storageKey] = ByteArray(32) { b -> b.toByte() } }

	private fun assertWorkDirGone() = assertEquals(emptyList(), Files.list(workRoot).use { it.toList() }, "a pasta de trabalho sobrou")

	@Test
	fun `the happy path publishes started, then completed with the frame count and the zip key`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> clock.advance(Duration.ofMillis(1500)) }

		useCase().process(event)

		assertEquals(listOf(ProcessingStarted::class, ProcessingCompleted::class), publisher.events.map { it::class })
		assertEquals(event.videoId, publisher.only<ProcessingStarted>().videoId)
		val completed = publisher.only<ProcessingCompleted>()
		assertEquals(event.videoId, completed.videoId)
		assertEquals(3, completed.frameCount)
		assertEquals("outputs/${event.videoId}/frames.zip", completed.zipKey)
		assertEquals(event.userId, completed.userId)
		assertEquals(event.userEmail, completed.userEmail)
		assertEquals(event.originalFilename, completed.originalFilename)
		assertEquals(1500, completed.durationMs)
		assertEquals(clock.instant(), completed.occurredAt)
		val zip = assertNotNull(storage.objects[completed.zipKey])
		assertEquals(zip.size.toLong(), completed.zipSizeBytes)
		ZipInputStream(zip.inputStream()).use { input ->
			assertEquals(listOf("frame_0001.png", "frame_0002.png", "frame_0003.png"), generateSequence { input.nextEntry?.name }.toList())
		}
		assertWorkDirGone()
	}

	@Test
	fun `started goes out before anything is downloaded, and completed only after the upload`() {
		val event = givenSource()

		useCase().process(event)

		assertEquals(
			listOf(
				"publish video.processing.started",
				"download ${event.storageKey}",
				"extract",
				"upload outputs/${event.videoId}/frames.zip",
				"publish video.processing.completed",
			),
			log.entries,
		)
	}

	@Test
	fun `the video is downloaded to a working folder of its own, named after the video`() {
		val event = givenSource()
		extractor.behavior = { video, _ ->
			assertTrue(video.startsWith(workRoot))
			assertTrue(workRoot.relativize(video).first().toString().startsWith("${event.videoId}-"))
		}

		useCase().process(event)

		assertEquals(1, extractor.inputs.size)
	}

	private class RecordingMetrics : ProcessingMetrics {
		val recorded = mutableListOf<Pair<ProcessingResult, Duration>>()
		override fun processed(result: ProcessingResult, elapsed: Duration) {
			recorded += result to elapsed
		}
	}

	private fun useCaseWith(metrics: ProcessingMetrics) = ProcessVideoUseCase(
		storage, extractor, ZipArchiver(), publisher, clock, workRoot,
		retryDelays = listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)),
		sleeper = { sleeps += it },
		metrics = metrics,
	)

	@Test
	fun `a completed video is reported as completed with the time it took`() {
		val metrics = RecordingMetrics()
		extractor.behavior = { _, _ -> clock.advance(Duration.ofMillis(1500)) }

		useCaseWith(metrics).process(givenSource())

		assertEquals(listOf(ProcessingResult.COMPLETED to Duration.ofMillis(1500)), metrics.recorded)
	}

	@Test
	fun `a definitive failure is reported as failed`() {
		val metrics = RecordingMetrics()
		extractor.behavior = { _, _ -> throw InvalidVideoException("inválido") }

		useCaseWith(metrics).process(givenSource())

		assertEquals(listOf(ProcessingResult.FAILED), metrics.recorded.map { it.first })
	}

	@Test
	fun `every way of giving the message back to the queue is reported as retry`() {
		val metrics = RecordingMetrics()
		val event = givenSource()
		publisher.failWhen = { if (it is ProcessingStarted) PublishFailedException("sem confirmação") else null }
		assertThrows<RetryableProcessingException> { useCaseWith(metrics).process(event) }
		publisher.failWhen = { if (it is ProcessingCompleted) PublishFailedException("sem confirmação") else null }
		assertThrows<RetryableProcessingException> { useCaseWith(metrics).process(event) }
		publisher.failWhen = { null }
		extractor.behavior = { _, _ -> throw IllegalStateException("inesperado") }
		assertThrows<RetryableProcessingException> { useCaseWith(metrics).process(event) }

		assertEquals(List(3) { ProcessingResult.RETRY }, metrics.recorded.map { it.first })
	}

	@Test
	fun `an invalid video publishes failed with the reason and ends normally`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> throw InvalidVideoException("O arquivo não é um vídeo válido.") }

		useCase().process(event)

		val failed = publisher.only<ProcessingFailed>()
		assertEquals("O arquivo não é um vídeo válido.", failed.reason)
		assertEquals(event.videoId, failed.videoId)
		assertEquals(event.userId, failed.userId)
		assertEquals(event.userEmail, failed.userEmail)
		assertEquals(event.originalFilename, failed.originalFilename)
		assertEquals(listOf(ProcessingStarted::class, ProcessingFailed::class), publisher.events.map { it::class })
		assertTrue(storage.uploadKeys.isEmpty())
		assertWorkDirGone()
	}

	@Test
	fun `a timeout publishes failed and ends normally`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> throw ProcessingTimeoutException(Duration.ofMinutes(10)) }

		useCase().process(event)

		assertContains(publisher.only<ProcessingFailed>().reason, "tempo")
		assertTrue(storage.uploadKeys.isEmpty())
		assertWorkDirGone()
	}

	@Test
	fun `a source object that does not exist publishes failed without retrying`() {
		val event = TestVideos.uploaded()

		useCase().process(event)

		assertContains(publisher.only<ProcessingFailed>().reason, "não foi encontrado")
		assertEquals(1, storage.downloadAttempts)
		assertEquals(emptyList(), sleeps)
		assertWorkDirGone()
	}

	@Test
	fun `a long reason is cut to 500 characters`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> throw InvalidVideoException("x".repeat(900)) }

		useCase().process(event)

		assertEquals(500, publisher.only<ProcessingFailed>().reason.length)
		assertWorkDirGone()
	}

	@Test
	fun `a storage failure that persists after 3 local attempts, waiting 2 s and 4 s, is retryable and publishes no failed`() {
		val event = givenSource()
		storage.failingDownloads = 10

		val failure = assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertEquals(3, storage.downloadAttempts)
		assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps)
		assertEquals(listOf(ProcessingStarted::class), publisher.events.map { it::class })
		assertNotNull(failure.cause)
		assertWorkDirGone()
	}

	@Test
	fun `a storage failure that goes away within the local attempts is not an error`() {
		val event = givenSource()
		storage.failingDownloads = 2

		useCase().process(event)

		assertEquals(3, storage.downloadAttempts)
		assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps)
		assertEquals(listOf(ProcessingStarted::class, ProcessingCompleted::class), publisher.events.map { it::class })
		assertWorkDirGone()
	}

	@Test
	fun `a retryable error raised by the extractor, such as a process killed by a signal, goes back to the queue with no failed event`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> throw RetryableProcessingException("ffmpeg encerrado por sinal") }

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertFalse(publisher.events.any { it is ProcessingFailed || it is ProcessingCompleted })
		assertWorkDirGone()
	}

	@Test
	fun `a failed upload is retried locally the same way and then is retryable`() {
		val event = givenSource()
		storage.failingUploads = 10

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertEquals(3, storage.uploadAttempts)
		assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)), sleeps)
		assertFalse(publisher.events.any { it is ProcessingFailed || it is ProcessingCompleted })
		assertWorkDirGone()
	}

	@Test
	fun `an unexpected error is retryable, logged with its stack trace, and publishes no failed`() {
		val event = givenSource()
		val cause = IllegalStateException("inesperado")
		extractor.behavior = { _, _ -> throw cause }

		val failure = assertThrows<RetryableProcessingException> { useCase().process(event) }

		val error = logs.events.single { it.level.toString() == "ERROR" }
		assertContains(error.formattedMessage, event.videoId.toString())
		assertEquals("java.lang.IllegalStateException", error.throwableProxy.className)

		assertEquals(cause, failure.cause)
		assertFalse(publisher.events.any { it is ProcessingFailed })
		assertWorkDirGone()
	}

	@Test
	fun `a publish failure of started is retryable and nothing is downloaded`() {
		val event = givenSource()
		publisher.failWhen = { PublishFailedException("sem confirmação") }

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertEquals(0, storage.downloadAttempts)
		assertWorkDirGone()
	}

	@Test
	fun `a publish failure of completed is retryable`() {
		val event = givenSource()
		publisher.failWhen = { if (it is ProcessingCompleted) PublishFailedException("sem confirmação") else null }

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertWorkDirGone()
	}

	@Test
	fun `a publish failure of failed is retryable too, so the failure is not lost`() {
		val event = givenSource()
		extractor.behavior = { _, _ -> throw InvalidVideoException("inválido") }
		publisher.failWhen = { if (it is ProcessingFailed) PublishFailedException("sem confirmação") else null }

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertWorkDirGone()
	}

	@Test
	fun `processing the same event twice writes the same key and publishes two completed`() {
		val event = givenSource()

		useCase().process(event)
		useCase().process(event)

		assertEquals(listOf("outputs/${event.videoId}/frames.zip", "outputs/${event.videoId}/frames.zip"), storage.uploadKeys)
		assertEquals(1, storage.objects.keys.count { it.startsWith("outputs/") })
		assertEquals(2, publisher.events.count { it is ProcessingCompleted })
		assertWorkDirGone()
	}

	@Test
	fun `two deliveries of the same video use different working folders`() {
		val event = givenSource()

		useCase().process(event)
		useCase().process(event)

		val folders = storage.downloadTargets.map { workRoot.relativize(it).first().toString() }
		assertEquals(2, folders.toSet().size)
	}

	@Test
	fun `the working folder is gone even when the cleanup has to remove nested files`() {
		val event = givenSource()
		extractor.behavior = { _, out ->
			Files.createDirectories(out.resolve("sub"))
			Files.writeString(out.resolve("sub/lixo.txt"), "x")
			throw IOException("disco cheio")
		}

		assertThrows<RetryableProcessingException> { useCase().process(event) }

		assertWorkDirGone()
	}
}
