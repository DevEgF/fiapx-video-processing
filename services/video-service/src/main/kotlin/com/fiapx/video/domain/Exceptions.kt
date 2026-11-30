package com.fiapx.video.domain

/** Falhas de regra do serviço. As mensagens vão para o usuário, por isso em português e sem dado interno. */
sealed class VideoException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class EmptyFileException : VideoException("O arquivo enviado está vazio.")

class UnsupportedFormatException(allowedExtensions: Collection<String>) :
	VideoException("Formato não suportado. Envie um vídeo ${allowedExtensions.joinToString(", ") { ".$it" }}.")

class FileTooLargeException(maxSizeBytes: Long) :
	VideoException("O arquivo excede o limite de ${maxSizeBytes / BYTES_PER_MEGABYTE} MB.") {
	private companion object {
		const val BYTES_PER_MEGABYTE = 1024L * 1024L
	}
}

/** Vídeo inexistente ou de outro usuário: o mesmo erro e a mesma mensagem nos dois casos. */
class VideoNotFoundException : VideoException("Vídeo não encontrado.")

/** Parâmetro de listagem inválido (página negativa, tamanho menor que 1). */
class InvalidListingException(message: String) : VideoException(message)

/** O armazenamento de objetos está fora do ar ou recusou a operação. */
class StorageUnavailableException(cause: Throwable) :
	VideoException("O armazenamento de vídeos está indisponível. Tente novamente em instantes.", cause)

/** A chave pedida não existe no armazenamento. */
class StoredObjectNotFoundException(key: String) : VideoException("Objeto não encontrado no armazenamento: $key")

/** O broker não confirmou a publicação (conexão, confirmação negativa, tempo esgotado ou sem rota). */
class PublishFailedException(message: String, cause: Throwable? = null) : VideoException(message, cause)
