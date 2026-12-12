package com.fiapx.auth.application

import com.fiapx.auth.domain.EmailAlreadyRegisteredException
import com.fiapx.auth.domain.InvalidRegistrationException
import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.domain.User
import com.fiapx.auth.domain.UserInputRules
import com.fiapx.auth.domain.UserRepository
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Cadastro: valida e normaliza a entrada, guarda só o hash da senha e recusa e-mail repetido. */
class RegisterUserUseCase(
	private val users: UserRepository,
	private val passwordHasher: PasswordHasher,
	private val clock: Clock,
) {

	fun register(name: String, email: String, password: String): User {
		val normalizedName = UserInputRules.normalizeName(name)
		val normalizedEmail = UserInputRules.normalizeEmail(email)
		val violations = UserInputRules.violations(normalizedName, normalizedEmail, password)
		if (violations.isNotEmpty()) {
			throw InvalidRegistrationException(violations)
		}
		val user = User(
			id = UUID.randomUUID(),
			name = normalizedName,
			email = normalizedEmail,
			passwordHash = passwordHasher.hash(password),
			// Precisão do TIMESTAMPTZ do PostgreSQL, para o valor gravado ser igual ao devolvido.
			createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS),
		)
		// Sem consulta prévia: a gravação condicional decide, inclusive na corrida de dois cadastros.
		if (!users.addIfEmailAvailable(user)) {
			throw EmailAlreadyRegisteredException()
		}
		return user
	}
}
