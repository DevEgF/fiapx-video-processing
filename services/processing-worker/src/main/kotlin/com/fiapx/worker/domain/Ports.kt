package com.fiapx.worker.domain

import java.nio.file.Path

/** Extrai um quadro por segundo do vídeo. Lança [InvalidVideoException] ou [ProcessingTimeoutException]. */
interface FrameExtractor {
	/** Devolve os arquivos de imagem gerados em [outputDir], em ordem de nome. */
	fun extract(video: Path, outputDir: Path): List<Path>
}

interface ObjectStorage {
	/** Baixa o objeto para [target]. Lança [StoredObjectNotFoundException] ou [StorageUnavailableException]. */
	fun download(key: String, target: Path)

	/** Envia [source] para [key], sobrescrevendo o que houver. Lança [StorageUnavailableException]. */
	fun upload(key: String, source: Path)
}

interface EventPublisher {
	/** Só retorna depois da confirmação positiva do broker. Lança [PublishFailedException]. */
	fun publish(event: ProcessingEvent)
}
