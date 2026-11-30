package com.fiapx.video.application

import java.util.concurrent.atomic.AtomicLong

/**
 * Orçamento de bytes de envios em andamento nesta réplica. O multipart grava o arquivo em disco inteiro antes do
 * controller rodar, então a decisão de aceitar ou recusar precisa vir antes da leitura do corpo, pelo tamanho
 * declarado. A reserva é atômica: o total reservado nunca passa de [capacityBytes] e nunca fica abaixo de zero.
 */
class UploadAdmission(val capacityBytes: Long) {

	private val reserved = AtomicLong(0)

	/** Bytes reservados agora. */
	val inFlightBytes: Long
		get() = reserved.get()

	/** Reserva [bytes] se couberem no orçamento; `false` (sem reservar nada) se não couberem. */
	fun tryReserve(bytes: Long): Boolean {
		require(bytes >= 0) { "bytes negativos" }
		while (true) {
			val current = reserved.get()
			if (bytes > capacityBytes - current) return false
			if (reserved.compareAndSet(current, current + bytes)) return true
		}
	}

	/** Devolve [bytes] ao orçamento; devolver a mais do que há reservado deixa zero, nunca negativo. */
	fun release(bytes: Long) {
		require(bytes >= 0) { "bytes negativos" }
		reserved.updateAndGet { maxOf(0L, it - bytes) }
	}
}
