package com.fiapx.worker.support

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import org.slf4j.LoggerFactory

/**
 * Guarda os eventos dos loggers indicados e não os deixa chegar ao console (a propagação para os
 * appenders do logger raiz fica desligada enquanto a captura está aberta). Serve aos testes que
 * provocam ERROR ou WARN de propósito: o teste confere o que foi registrado e a saída fica limpa.
 */
class LogCapture private constructor(private val loggers: List<Logger>) : AutoCloseable {

	private val appender = ListAppender<ILoggingEvent>().apply { start() }
	private val previousAdditivity = loggers.map { it.isAdditive }

	init {
		loggers.forEach {
			it.addAppender(appender)
			it.isAdditive = false
		}
	}

	val events: List<ILoggingEvent>
		get() = appender.list.toList()

	override fun close() {
		loggers.forEachIndexed { index, logger ->
			logger.detachAppender(appender)
			logger.isAdditive = previousAdditivity[index]
		}
		appender.stop()
	}

	companion object {
		/** Executa [block] capturando os loggers de nome [loggerNames] (nome da classe ou categoria). */
		/** Abre a captura sem bloco (para `@BeforeEach`); quem abre fecha com `close()` (`@AfterEach`). */
		fun open(vararg loggerNames: String): LogCapture = LogCapture(loggerNames.map { LoggerFactory.getLogger(it) as Logger })

		fun <T> capturing(vararg loggerNames: String, block: (LogCapture) -> T): T =
			LogCapture(loggerNames.map { LoggerFactory.getLogger(it) as Logger }).use(block)
	}
}
