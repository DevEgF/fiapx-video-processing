package com.fiapx.worker.infrastructure

import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Apaga o que uma execução anterior deixou na pasta de trabalho. O `emptyDir` sobrevive à reinicialização do contêiner
 * (OOM, falha), então pastas de processamentos interrompidos ficariam para sempre. Roda na criação do bean, antes de o
 * contêiner de escuta começar a consumir: nada em andamento usa a pasta nesse momento.
 */
class WorkDirCleaner(root: Path) {

	/** Recusa na construção uma pasta insegura (relativa ou raiz): nada é apagado. */
	private val root: Path = SafeWorkDir.requireSafe(root)

	fun clean() {
		if (!Files.isDirectory(root)) return
		val leftovers = Files.list(root).use { it.toList() }
		for (leftover in leftovers) {
			if (!deleteWithoutFollowingLinks(leftover)) log.warn("workdir.cleanup-failed path={}", leftover.fileName)
		}
		if (leftovers.isNotEmpty()) log.info("workdir.cleaned removed={}", leftovers.size)
	}

	/** `walkFileTree` não segue links por padrão: um link é apagado como link e o destino fica intacto. */
	private fun deleteWithoutFollowingLinks(path: Path): Boolean = try {
		Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
			override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
				Files.delete(file)
				return FileVisitResult.CONTINUE
			}

			override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
				if (exc != null) throw exc
				Files.delete(dir)
				return FileVisitResult.CONTINUE
			}
		})
		true
	} catch (e: IOException) {
		false
	}

	private companion object {
		val log = LoggerFactory.getLogger(WorkDirCleaner::class.java)
	}
}
