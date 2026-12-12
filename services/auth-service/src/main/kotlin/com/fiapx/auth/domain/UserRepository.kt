package com.fiapx.auth.domain

/** Porta de persistência dos usuários. */
interface UserRepository {

	/**
	 * Grava o usuário se o e-mail ainda não estiver cadastrado; devolve `false` se já estiver.
	 * A decisão é atômica: dois cadastros simultâneos do mesmo e-mail nunca gravam os dois.
	 */
	fun addIfEmailAvailable(user: User): Boolean

	/** Busca pelo e-mail já normalizado. */
	fun findByEmail(email: String): User?
}
