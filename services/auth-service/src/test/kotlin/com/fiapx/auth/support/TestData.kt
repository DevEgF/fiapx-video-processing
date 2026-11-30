package com.fiapx.auth.support

import java.security.SecureRandom
import java.util.UUID

/**
 * Dados de teste gerados em tempo de execução. Nenhuma senha fica escrita no código:
 * o verificador de segredos do repositório acusa valor literal perto de e-mail ou usuário.
 */
object TestData {

	private val random = SecureRandom()
	private val characters: List<Char> = ('a'..'z') + ('A'..'Z') + ('0'..'9')

	/** Cadeia aleatória de letras e dígitos (uma senha de teste com o tamanho pedido). */
	fun randomPassword(length: Int = 16): String =
		(1..length).map { characters[random.nextInt(characters.size)] }.joinToString("")

	/** E-mail que nenhum outro teste usa (o banco dos testes de integração é compartilhado). */
	fun uniqueEmail(prefix: String = "pessoa"): String = "$prefix-${UUID.randomUUID()}@fiapx.test"
}
