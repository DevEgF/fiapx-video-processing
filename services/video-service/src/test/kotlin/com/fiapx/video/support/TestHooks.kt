package com.fiapx.video.support

import com.fiapx.video.domain.StatusTransition
import com.fiapx.video.domain.StoredObject
import com.fiapx.video.domain.TransitionResult
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStorage
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.io.FilterInputStream
import java.io.InputStream
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Ganchos dos testes sobre os adaptadores reais (o contexto é um só, compartilhado): fazer as próximas gravações de
 * estado falharem como um banco que caiu, fazer o armazenamento falhar e observar se cada fluxo aberto foi fechado.
 * Sem gancho armado, os adaptadores se comportam exatamente como em produção.
 */
object TestHooks {

	/** Quantas das próximas gravações de transição ainda devem falhar. */
	val transitionFailures = AtomicInteger(0)

	/** Quantas gravações de transição foram tentadas (com falha ou não) desde o último [reset]. */
	val transitionCalls = AtomicInteger(0)

	/** A exceção que a gravação lança enquanto [transitionFailures] for positivo. */
	val transitionFailure = AtomicReference<() -> RuntimeException> { org.springframework.dao.DataAccessResourceFailureException("banco indisponível (simulado)") }

	val openFailure = AtomicReference<RuntimeException?>(null)

	/** Se armado, o próximo fluxo aberto falha com a exceção dada depois de entregar tantos bytes. */
	val readFailure = AtomicReference<Pair<Long, () -> Exception>?>(null)

	val openedStreams = CopyOnWriteArrayList<TrackedStream>()

	fun reset() {
		transitionFailures.set(0)
		transitionCalls.set(0)
		transitionFailure.set { org.springframework.dao.DataAccessResourceFailureException("banco indisponível (simulado)") }
		openFailure.set(null)
		readFailure.set(null)
		openedStreams.clear()
	}

	class TrackedStream(inner: InputStream, private val failAfter: Long? = null, private val failure: (() -> Exception)? = null) :
		FilterInputStream(inner) {
		@Volatile
		var closed = false
			private set

		@Volatile
		var aborted = false

		/** Devolvido ao armazenamento: fechado ou abortado. */
		val released: Boolean get() = closed || aborted

		val bytesRead = java.util.concurrent.atomic.AtomicLong(0)

		override fun read(): Int {
			val value = read(single, 0, 1)
			return if (value < 0) -1 else single[0].toInt() and 0xFF
		}

		override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
			if (failAfter != null && bytesRead.get() >= failAfter) throw checkNotNull(failure).invoke()
			val limit = if (failAfter == null) length else minOf(length.toLong(), failAfter - bytesRead.get()).toInt()
			val count = super.read(buffer, offset, limit)
			if (count > 0) bytesRead.addAndGet(count.toLong())
			return count
		}

		private val single = ByteArray(1)

		override fun close() {
			closed = true
			super.close()
		}
	}

	internal fun checkTransition() {
		transitionCalls.incrementAndGet()
		while (true) {
			val remaining = transitionFailures.get()
			if (remaining <= 0) return
			if (transitionFailures.compareAndSet(remaining, remaining - 1)) throw transitionFailure.get().invoke()
		}
	}
}

private class HookedVideoRepository(private val delegate: VideoRepository) : VideoRepository by delegate {

	override fun applyTransition(videoId: UUID, transition: StatusTransition, at: Instant): TransitionResult {
		TestHooks.checkTransition()
		return delegate.applyTransition(videoId, transition, at)
	}

	override fun failWithNotification(videoId: UUID, reason: String, eventId: UUID, at: Instant): TransitionResult {
		TestHooks.checkTransition()
		return delegate.failWithNotification(videoId, reason, eventId, at)
	}
}

private class HookedVideoStorage(private val delegate: VideoStorage) : VideoStorage by delegate {

	override fun open(key: String): StoredObject {
		TestHooks.openFailure.get()?.let { throw it }
		val opened = delegate.open(key)
		val failing = TestHooks.readFailure.getAndSet(null)
		val tracked = TestHooks.TrackedStream(opened.stream, failing?.first, failing?.second)
		TestHooks.openedStreams += tracked
		return StoredObject(tracked, opened.sizeBytes) {
			tracked.aborted = true
			opened.abort()
		}
	}
}

/** Embrulha o repositório e o armazenamento reais com os ganchos acima; importada pela base [IntegrationTest]. */
@TestConfiguration(proxyBeanMethods = false)
class TestHooksConfiguration {

	companion object {
		@Bean
		@JvmStatic
		fun testHooksPostProcessor(): BeanPostProcessor = object : BeanPostProcessor {
			override fun postProcessAfterInitialization(bean: Any, beanName: String): Any = when {
				beanName == "videoRepository" && bean is VideoRepository -> HookedVideoRepository(bean)
				beanName == "videoStorage" && bean is VideoStorage -> HookedVideoStorage(bean)
				else -> bean
			}
		}
	}
}
