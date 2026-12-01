package com.fiapx.notification.support

import java.security.SecureRandom
import java.util.UUID

/**
 * Dados de teste gerados em tempo de execução. Nenhuma senha nem chave fica escrita no código:
 * o verificador de segredos do repositório acusa valor literal perto de nome de credencial.
 */
object TestData {

	private val random = SecureRandom()
	private val characters: List<Char> = ('a'..'z') + ('A'..'Z') + ('0'..'9')

	/** Cadeia aleatória de letras e dígitos (credencial de teste com o tamanho pedido). */
	fun randomToken(length: Int = 20): String =
		(1..length).map { characters[random.nextInt(characters.size)] }.joinToString("")

	/** E-mail que nenhum outro teste usa (o banco dos testes de integração é compartilhado). */
	fun uniqueEmail(prefix: String = "pessoa"): String = "$prefix-${UUID.randomUUID()}@fiapx.test"

	/** Bytes pseudoaleatórios (o conteúdo não importa, só que volte igual). */
	fun randomBytes(size: Int): ByteArray = ByteArray(size).also { random.nextBytes(it) }
}
