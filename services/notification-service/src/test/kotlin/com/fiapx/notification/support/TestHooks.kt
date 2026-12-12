package com.fiapx.notification.support

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.domain.EmailSender
import com.fiapx.notification.domain.ProcessingFailed
import com.fiapx.notification.infrastructure.messaging.ProcessingFailedParser
import tools.jackson.databind.json.JsonMapper
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Ganchos dos testes sobre o envio real (o contexto é um só, compartilhado): fazer os próximos envios falharem, ou parar
 * um envio até o teste liberar. Sem gancho armado, o adaptador SMTP se comporta exatamente como em produção.
 */
object TestHooks {

	/** Os destinatários de cada tentativa de envio (com falha ou não) desde o último [reset]. */
	val attempts = CopyOnWriteArrayList<String>()

	/** Quantos dos próximos envios ainda devem falhar, e com que exceção. */
	val failures = AtomicInteger(0)
	val failure = AtomicReference<() -> RuntimeException> { error("falha não configurada") }

	/** Se armado, chamado no início de cada envio (para parar uma entrega no meio da transação). */
	val beforeSend = AtomicReference<((EmailMessage) -> Unit)?>(null)

	/** Se armado, chamado uma só vez depois de um envio que **deu certo** (para quebrar a transação depois do envio). */
	val afterSend = AtomicReference<(() -> Unit)?>(null)

	/** Se armado, a próxima leitura de uma mensagem falha com esta exceção (um defeito que escapa do consumidor). */
	val parseFailure = AtomicReference<RuntimeException?>(null)

	fun reset() {
		attempts.clear()
		failures.set(0)
		beforeSend.set(null)
		afterSend.set(null)
		parseFailure.set(null)
	}

	internal fun intercept(message: EmailMessage) {
		attempts += message.to
		beforeSend.get()?.invoke(message)
		while (true) {
			val remaining = failures.get()
			if (remaining <= 0) return
			if (failures.compareAndSet(remaining, remaining - 1)) throw failure.get().invoke()
		}
	}
}

private class HookedEmailSender(private val delegate: EmailSender) : EmailSender {
	override fun send(message: EmailMessage) {
		TestHooks.intercept(message)
		delegate.send(message)
		TestHooks.afterSend.getAndSet(null)?.invoke()
	}
}

private class HookedParser(private val delegate: ProcessingFailedParser) : ProcessingFailedParser(JsonMapper.builder().build()) {
	override fun parse(body: ByteArray): ProcessingFailed {
		TestHooks.parseFailure.getAndSet(null)?.let { throw it }
		return delegate.parse(body)
	}
}

/** Embrulha o envio real com os ganchos acima; importada pela base [IntegrationTest]. */
@TestConfiguration(proxyBeanMethods = false)
class TestHooksConfiguration {

	companion object {
		@Bean
		@JvmStatic
		fun testHooksPostProcessor(): BeanPostProcessor = object : BeanPostProcessor {
			override fun postProcessAfterInitialization(bean: Any, beanName: String): Any =
				when {
					beanName == "emailSender" && bean is EmailSender -> HookedEmailSender(bean)
					beanName == "processingFailedParser" && bean is ProcessingFailedParser -> HookedParser(bean)
					else -> bean
				}
		}
	}
}
