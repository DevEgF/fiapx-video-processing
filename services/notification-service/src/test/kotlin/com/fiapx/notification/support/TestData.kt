package com.fiapx.notification.support

import java.util.UUID

/** Dados de teste gerados em tempo de execução (nenhum valor fica escrito no código). */
object TestData {

	/** E-mail que nenhum outro teste usa (o banco dos testes de integração é compartilhado). */
	fun uniqueEmail(prefix: String = "pessoa"): String = "$prefix-${UUID.randomUUID()}@fiapx.test"
}
