package com.fiapx.worker.support

import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.ObjectStorage
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pontos de observação e de falha injetados no extrator e no armazenamento reais dentro do contexto de teste.
 * Tudo o mais (broker, contêiner de escuta, S3, ffmpeg) é real.
 */
class WorkerHooks {
	/** Chamado no início de toda extração, antes do ffmpeg. */
	@Volatile var beforeExtract: (() -> Unit)? = null

	/** Se definido, todo download falha com a exceção devolvida. */
	@Volatile var downloadFailure: (() -> Throwable)? = null

	val extractions = AtomicInteger()
	val downloadAttempts = AtomicInteger()
	private val running = AtomicInteger()
	private val peak = AtomicInteger()

	val maxConcurrentExtractions: Int get() = peak.get()

	fun reset() {
		beforeExtract = null
		downloadFailure = null
		extractions.set(0)
		downloadAttempts.set(0)
		running.set(0)
		peak.set(0)
	}

	fun trackExtraction(block: () -> List<Path>): List<Path> {
		extractions.incrementAndGet()
		peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
		try {
			beforeExtract?.invoke()
			return block()
		} finally {
			running.decrementAndGet()
		}
	}
}

private class HookedFrameExtractor(private val delegate: FrameExtractor, private val hooks: WorkerHooks) : FrameExtractor {
	override fun extract(video: Path, outputDir: Path): List<Path> = hooks.trackExtraction { delegate.extract(video, outputDir) }
}

private class HookedObjectStorage(private val delegate: ObjectStorage, private val hooks: WorkerHooks) : ObjectStorage {
	override fun download(key: String, target: Path) {
		hooks.downloadAttempts.incrementAndGet()
		hooks.downloadFailure?.let { throw it() }
		delegate.download(key, target)
	}

	override fun upload(key: String, source: Path) = delegate.upload(key, source)
}

@TestConfiguration(proxyBeanMethods = false)
class WorkerHooksConfiguration {

	@Bean
	fun workerHooks() = WorkerHooks()

	companion object {
		/** Embrulha o extrator e o armazenamento reais; estático para o pós-processador existir antes dos outros beans. */
		@Bean
		@JvmStatic
		fun hookingPostProcessor(hooks: org.springframework.beans.factory.ObjectProvider<WorkerHooks>) = object : BeanPostProcessor {
			override fun postProcessAfterInitialization(bean: Any, beanName: String): Any = when (bean) {
				is FrameExtractor -> HookedFrameExtractor(bean, hooks.getObject())
				is ObjectStorage -> HookedObjectStorage(bean, hooks.getObject())
				else -> bean
			}
		}
	}
}
