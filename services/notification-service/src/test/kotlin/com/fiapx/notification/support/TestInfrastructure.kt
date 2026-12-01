package com.fiapx.notification.support

import org.testcontainers.postgresql.PostgreSQLContainer

/**
 * Infraestrutura compartilhada por toda a JVM de teste: cada peça sobe na primeira vez que alguém a usa e vale para todas as
 * classes. Nenhum teste sobe um conjunto próprio.
 */
object TestInfrastructure {

	val postgres: PostgreSQLContainer by lazy { PostgreSQLContainer("postgres:17.9-alpine").apply { start() } }

	val rabbit: RabbitContainer by lazy {
		RabbitContainer().apply {
			start()
			importDefinitions()
		}
	}

	val smtp: SmtpServer by lazy { SmtpServer().apply { start() } }
}
