package com.fiapx.worker.support

import com.fiapx.worker.domain.EventPublisher
import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.ObjectStorage
import com.fiapx.worker.domain.ProcessingEvent
import com.fiapx.worker.domain.StorageUnavailableException
import com.fiapx.worker.domain.StoredObjectNotFoundException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/** Relógio que só anda quando o teste manda. */
class MutableClock(private var now: Instant = Instant.parse("2026-11-23T14:05:12Z")) : Clock() {
	override fun getZone() = ZoneOffset.UTC
	override fun withZone(zone: java.time.ZoneId?): Clock = this
	override fun instant(): Instant = now
	fun advance(duration: Duration) {
		now = now.plus(duration)
	}
}

/** Linha do tempo comum aos dublês, para os testes conferirem a ordem das chamadas. */
class CallLog {
	val entries = CopyOnWriteArrayList<String>()
	fun add(entry: String) {
		entries.add(entry)
	}
}

class RecordingPublisher(private val log: CallLog = CallLog()) : EventPublisher {
	val events = CopyOnWriteArrayList<ProcessingEvent>()

	/** Se definido, falha em [publish] quando o evento satisfaz o predicado. */
	@Volatile
	var failWhen: ((ProcessingEvent) -> Throwable?)? = null

	override fun publish(event: ProcessingEvent) {
		failWhen?.invoke(event)?.let { throw it }
		events.add(event)
		log.add("publish ${event.routingKey}")
	}

	inline fun <reified T : ProcessingEvent> only(): T = events.filterIsInstance<T>().single()
}

/** Armazenamento em memória: `download` grava os bytes guardados; `upload` guarda o conteúdo do arquivo. */
class InMemoryObjectStorage(private val log: CallLog = CallLog()) : ObjectStorage {
	val objects = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
	val downloadTargets = CopyOnWriteArrayList<Path>()
	val uploadKeys = CopyOnWriteArrayList<String>()

	@Volatile var downloadAttempts = 0
	@Volatile var uploadAttempts = 0

	/** Quantas das próximas tentativas de download falham com [StorageUnavailableException]. */
	@Volatile var failingDownloads = 0
	@Volatile var failingUploads = 0

	override fun download(key: String, target: Path) {
		downloadAttempts++
		log.add("download $key")
		if (failingDownloads > 0) {
			failingDownloads--
			throw StorageUnavailableException(java.io.IOException("armazenamento fora do ar"))
		}
		val content = objects[key] ?: throw StoredObjectNotFoundException(key)
		downloadTargets.add(target)
		Files.write(target, content)
	}

	override fun upload(key: String, source: Path) {
		uploadAttempts++
		log.add("upload $key")
		if (failingUploads > 0) {
			failingUploads--
			throw StorageUnavailableException(java.io.IOException("armazenamento fora do ar"))
		}
		uploadKeys.add(key)
		objects[key] = Files.readAllBytes(source)
	}
}

/** Extrator que cria [frames] arquivos `frame_NNNN.png` ou faz o que o teste mandar. */
class FakeFrameExtractor(private val frames: Int = 3, private val log: CallLog = CallLog()) : FrameExtractor {
	@Volatile var behavior: ((Path, Path) -> Unit)? = null
	val inputs = CopyOnWriteArrayList<Path>()

	override fun extract(video: Path, outputDir: Path): List<Path> {
		log.add("extract")
		inputs.add(video)
		behavior?.invoke(video, outputDir)
		Files.createDirectories(outputDir)
		return (1..frames).map { index ->
			outputDir.resolve("frame_%04d.png".format(index)).also { Files.write(it, ByteArray(64) { _ -> index.toByte() }) }
		}
	}
}
