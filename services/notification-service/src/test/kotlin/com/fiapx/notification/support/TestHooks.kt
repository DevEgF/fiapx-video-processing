package com.fiapx.notification.support

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.domain.EmailSender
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

	fun reset() {
		attempts.clear()
		failures.set(0)
		beforeSend.set(null)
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
				if (beanName == "emailSender" && bean is EmailSender) HookedEmailSender(bean) else bean
		}
	}
}
