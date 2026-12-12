package com.fiapx.worker.application

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ZipArchiver {

	/**
	 * Grava em [target] um zip com uma entrada por arquivo, pelo nome base e na ordem dada. Devolve o tamanho.
	 * Cada arquivo é apagado assim que entra no zip: os quadros e o zip crescente não ocupam o disco ao mesmo tempo.
	 */
	fun zip(files: List<Path>, target: Path): Long {
		require(files.isNotEmpty()) { "não há arquivos para compactar" }
		ZipOutputStream(Files.newOutputStream(target)).use { zip ->
			// PNG já é comprimido: o nível mais rápido basta.
			zip.setLevel(Deflater.BEST_SPEED)
			for (file in files) {
				zip.putNextEntry(ZipEntry(file.fileName.toString()))
				Files.copy(file, zip)
				zip.closeEntry()
				Files.delete(file)
			}
		}
		return Files.size(target)
	}
}
