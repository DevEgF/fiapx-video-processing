package com.fiapx.notification.support

/** Espera uma condição que depende de outra thread (consumidor de fila): repete até [timeoutMillis] e falha com [message]. */
object Eventually {

	fun await(message: String, timeoutMillis: Long = 30_000, condition: () -> Boolean) {
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (System.currentTimeMillis() < deadline) {
			if (condition()) return
			Thread.sleep(100)
		}
		check(condition()) { message }
	}
}
