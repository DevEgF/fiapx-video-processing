package com.fiapx.auth.domain

import java.time.Instant
import java.util.UUID

/** Usuário cadastrado. O e-mail já vem normalizado ([UserInputRules.normalizeEmail]); a senha só existe como hash. */
data class User(
	val id: UUID,
	val name: String,
	val email: String,
	val passwordHash: String,
	val createdAt: Instant,
)
