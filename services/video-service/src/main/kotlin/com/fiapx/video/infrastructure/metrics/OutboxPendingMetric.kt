package com.fiapx.video.infrastructure.metrics

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * `fiapx_outbox_pending`: quantas linhas do outbox ainda não foram publicadas. O valor é atualizado em segundo plano e a coleta só
 * lê o último: com o banco fora a consulta pode demorar, e a coleta do Prometheus não pode esperar por ela. Se a consulta
 * falha, o valor vira NaN (série sem dado) em vez de derrubar a coleta ou mostrar um número velho como se fosse atual.
 */
class OutboxPendingMetric(
	private val jdbc: JdbcClient,
	private val refreshSeconds: Long = REFRESH_SECONDS,
) : MeterBinder, AutoCloseable {

	private val value = AtomicReference(Double.NaN)

	private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
		Thread(task, "outbox-pending-metric").apply { isDaemon = true }
	}

	override fun bindTo(registry: MeterRegistry) {
		Gauge.builder("fiapx.outbox.pending", value) { it.get() }
			.description("Linhas do outbox ainda não publicadas")
			.register(registry)
		refresh() // a primeira leitura já na subida: o banco está no ar (o Flyway acabou de rodar)
		executor.scheduleWithFixedDelay(::refresh, refreshSeconds, refreshSeconds, TimeUnit.SECONDS)
	}

	private fun refresh() {
		value.set(
			try {
				jdbc.sql("SELECT count(*) FROM outbox WHERE published_at IS NULL").query(Long::class.java).single().toDouble()
			} catch (failure: Exception) {
				log.debug("outbox.pending_metric_failed reason={}", failure.message)
				Double.NaN
			},
		)
	}

	override fun close() {
		executor.shutdownNow()
	}

	companion object {
		const val REFRESH_SECONDS = 2L
		private val log = LoggerFactory.getLogger(OutboxPendingMetric::class.java)
	}
}
