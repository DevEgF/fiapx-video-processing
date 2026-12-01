package com.fiapx.notification.support

import java.nio.file.Files
import java.nio.file.Path

/**
 * Raiz do repositório, passada aos testes pelo plugin de convenção (propriedade `fiapx.repo-root`).
 * Os testes leem os artefatos canônicos (`definitions.json`, os arquivos de `contracts/events`), não cópias.
 */
object RepositoryRoot {

	val path: Path = Path.of(checkNotNull(System.getProperty("fiapx.repo-root")) { "fiapx.repo-root não definida" })

	fun file(relative: String): Path = path.resolve(relative).also { check(Files.exists(it)) { "não existe: $it" } }

	fun text(relative: String): String = Files.readString(file(relative))
}
