package com.fiapx.auth.application

import com.fiapx.auth.domain.AccessToken
import com.fiapx.auth.domain.InvalidCredentialsException
import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.domain.TokenIssuer
import com.fiapx.auth.domain.UserInputRules
import com.fiapx.auth.domain.UserRepository
import java.util.UUID

/** Login: troca e-mail e senha por um token de acesso. */
class LoginUseCase(
	private val users: UserRepository,
	private val passwordHasher: PasswordHasher,
	private val tokenIssuer: TokenIssuer,
) {

	/**
	 * Hash fixo, calculado uma vez com o mesmo algoritmo e custo dos hashes reais. Quando o e-mail
	 * não existe, a senha é comparada com ele, para o tempo de resposta não revelar se o e-mail está
	 * cadastrado. O texto de origem é aleatório e descartado: nenhuma senha confere com este hash.
	 */
	private val hashForUnknownEmail: String = passwordHasher.hash(UUID.randomUUID().toString())

	fun login(email: String, password: String): AccessToken {
		val user = users.findByEmail(UserInputRules.normalizeEmail(email))
		val passwordMatches = passwordHasher.matches(password, user?.passwordHash ?: hashForUnknownEmail)
		if (user == null || !passwordMatches) {
			throw InvalidCredentialsException()
		}
		return tokenIssuer.issue(user)
	}
}
