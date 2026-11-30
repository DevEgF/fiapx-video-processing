package com.fiapx.worker.domain

import java.time.Duration

/** O arquivo não é um vídeo que o ffmpeg consiga ler. Repetir não adianta. */
class InvalidVideoException(val reason: String) : RuntimeException(reason)

/** O ffmpeg passou do tempo máximo e foi encerrado. Repetir não adianta. */
class ProcessingTimeoutException(val limit: Duration) : RuntimeException("ffmpeg passou de $limit")

/** O objeto não existe no armazenamento. Repetir não adianta. */
class StoredObjectNotFoundException(key: String) : RuntimeException("objeto inexistente: $key")

/** Falha de E/S do armazenamento (rede, servidor, disco local). Pode passar sozinha. */
class StorageUnavailableException(cause: Throwable) : RuntimeException("armazenamento indisponível: ${cause.message}", cause)

/** O evento não foi publicado com confirmação do broker. */
class PublishFailedException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * O processamento falhou por um motivo que pode passar: a mensagem deve voltar à fila. Quem decide a falha final é a
 * fila de mensagens mortas, depois do limite de entregas.
 */
class RetryableProcessingException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
