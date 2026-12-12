package com.fiapx.worker.infrastructure

import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * A regra da pasta de trabalho, num só lugar: quem apaga ([WorkDirCleaner]) e quem liga a propriedade
 * ([WorkerProperties]) a usam. A pasta é esvaziada na partida; um valor relativo (o vazio vira o diretório atual) ou
 * uma raiz apagaria o que não é do worker.
 */
object SafeWorkDir {

	/** Converte o texto com a API simples do sistema de arquivos (sem conversões do Spring) e aplica a regra. */
	fun parse(text: String): Path {
		val path = try {
			Path.of(text)
		} catch (e: InvalidPathException) {
			throw IllegalArgumentException(message(text), e)
		}
		return requireSafe(path)
	}

	/** Devolve o caminho normalizado, ou recusa: precisa ser absoluto e não ser uma raiz (`/work` é aceito). */
	fun requireSafe(path: Path): Path {
		val normalized = path.normalize()
		require(normalized.isAbsolute && normalized.root != normalized && normalized.nameCount >= 1) { message(path.toString()) }
		return normalized
	}

	private fun message(value: String) =
		"Valor inseguro para app.worker.work-dir: '$value'. Informe um caminho absoluto que não seja a raiz do sistema de arquivos (por exemplo, /work)."
}
