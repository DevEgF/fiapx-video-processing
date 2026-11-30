package com.fiapx.auth.domain

import java.util.Locale

/**
 * Regras de entrada do cadastro: normalização e limites de cada campo. Ficam no domínio, num só
 * lugar, para valerem igual em qualquer porta de entrada; a camada HTTP só converte o JSON.
 */
object UserInputRules {

	const val NAME_MAX_LENGTH = 120
	const val EMAIL_MAX_LENGTH = 254
	const val PASSWORD_MIN_LENGTH = 8

	/** Limite do BCrypt: ele só considera os primeiros 72 bytes da senha (e recusa mais que isso). */
	const val PASSWORD_MAX_LENGTH = 72

	// Parte local sem espaço nem arroba; domínio com pelo menos um ponto e rótulos sem hífen nas pontas.
	private val emailPattern = Regex(
		"^[A-Za-z0-9._%+'-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+$",
	)

	fun normalizeName(rawName: String): String = rawName.trim()

	fun normalizeEmail(rawEmail: String): String = rawEmail.trim().lowercase(Locale.ROOT)

	/** Mensagens das regras violadas pelos valores já normalizados; vazia se estiver tudo certo. */
	fun violations(name: String, email: String, password: String): List<String> = buildList {
		if (characterCount(name) !in 1..NAME_MAX_LENGTH) {
			add("O nome deve ter entre 1 e $NAME_MAX_LENGTH caracteres.")
		}
		// O formato aceito só tem ASCII, então aqui caracteres e unidades UTF-16 coincidem.
		if (email.length > EMAIL_MAX_LENGTH || !emailPattern.matches(email)) {
			add("Informe um e-mail válido, com até $EMAIL_MAX_LENGTH caracteres.")
		}
		if (characterCount(password) !in PASSWORD_MIN_LENGTH..PASSWORD_MAX_LENGTH || exceedsBcryptLimit(password)) {
			add("A senha deve ter entre $PASSWORD_MIN_LENGTH e $PASSWORD_MAX_LENGTH caracteres (até $PASSWORD_MAX_LENGTH bytes).")
		}
	}

	/**
	 * Caracteres de fato (pontos de código), não unidades UTF-16: um emoji conta como um, como no
	 * VARCHAR do PostgreSQL. `String.length` contaria dois.
	 */
	private fun characterCount(text: String): Int = text.codePointCount(0, text.length)

	/** Caracteres acentuados ocupam mais de um byte: 72 caracteres podem passar de 72 bytes. */
	fun exceedsBcryptLimit(password: String): Boolean = password.toByteArray(Charsets.UTF_8).size > PASSWORD_MAX_LENGTH
}
