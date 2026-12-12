package com.fiapx.auth.domain

/** Porta do algoritmo de hash de senha. */
interface PasswordHasher {

	fun hash(rawPassword: String): String

	/** `false` para senha que não confere, inclusive quando ela não poderia ter sido cadastrada. */
	fun matches(rawPassword: String, passwordHash: String): Boolean
}
