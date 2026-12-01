package com.fiapx.notification.infrastructure

/**
 * Endereço de e-mail de usuário não vai para o log. Recusa de destinatário, por exemplo, traz o endereço no texto da
 * exceção do servidor de e-mail (`550 ... <usuario@dominio>`). Tudo o que este serviço registra sobre uma falha passa por aqui.
 */
internal object LogSafety {

	private val address = Regex("[A-Za-z0-9._%+'=-]+@[A-Za-z0-9.-]+")

	fun mask(text: String?): String = text?.let { address.replace(it, "***") } ?: "null"

	/**
	 * Cópia da falha, com a pilha original e o texto (de cada causa) sem endereços, para registrar ou para carregar como causa
	 * de outra exceção. O texto leva o nome da classe original no começo, como o `toString` da exceção.
	 */
	fun safe(failure: Throwable): Throwable = copy(failure, 0)

	private fun copy(failure: Throwable, depth: Int): Throwable {
		val cause = failure.cause?.takeIf { depth < MAX_CAUSE_DEPTH && it !== failure }?.let { copy(it, depth + 1) }
		return SafeFailure(mask(failure.toString()), cause).also { it.stackTrace = failure.stackTrace }
	}

	private const val MAX_CAUSE_DEPTH = 10
}

/** A falha original sem endereços de e-mail ([LogSafety.safe]); `toString` é o texto mascarado. */
internal class SafeFailure(private val text: String, cause: Throwable?) : RuntimeException(text, cause) {
	override fun toString(): String = text
}
