package com.fiapx.worker.infrastructure

import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path

/**
 * Apaga o que uma execução anterior deixou na pasta de trabalho. O `emptyDir` sobrevive à reinicialização do contêiner
 * (OOM, falha), então pastas de processamentos interrompidos ficariam para sempre. Roda na criação do bean, antes de o
 * contêiner de escuta começar a consumir: nada em andamento usa a pasta nesse momento.
 */
class WorkDirCleaner(private val root: Path) {

	fun clean() {
		if (!Files.isDirectory(root)) return
		val leftovers = Files.list(root).use { it.toList() }
		for (leftover in leftovers) {
			if (!leftover.toFile().deleteRecursively()) log.warn("workdir.cleanup-failed path={}", leftover.fileName)
		}
		if (leftovers.isNotEmpty()) log.info("workdir.cleaned removed={}", leftovers.size)
	}

	private companion object {
		val log = LoggerFactory.getLogger(WorkDirCleaner::class.java)
	}
}
