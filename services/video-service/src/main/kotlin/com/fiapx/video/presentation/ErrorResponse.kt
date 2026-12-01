package com.fiapx.video.presentation

/** Corpo de toda resposta de erro: `{code, message}`, com a mensagem em português. */
data class ErrorResponse(val code: String, val message: String)

/**
 * Códigos de erro. Os do domínio vêm do contrato (seção 3.2); os genéricos valem para os quatro
 * serviços: 401 `UNAUTHORIZED` (sem autenticação válida), 403 `FORBIDDEN` (negado), 404 `NOT_FOUND`,
 * 405 `METHOD_NOT_ALLOWED` e 500 `INTERNAL_ERROR`.
 */
object ErrorCodes {
	const val VALIDATION_ERROR = "VALIDATION_ERROR"
	const val UNSUPPORTED_FORMAT = "UNSUPPORTED_FORMAT"
	const val EMPTY_FILE = "EMPTY_FILE"
	const val FILE_TOO_LARGE = "FILE_TOO_LARGE"
	const val LENGTH_REQUIRED = "LENGTH_REQUIRED"
	const val UPLOAD_CAPACITY_EXCEEDED = "UPLOAD_CAPACITY_EXCEEDED"
	const val STORAGE_UNAVAILABLE = "STORAGE_UNAVAILABLE"
	const val VIDEO_NOT_FOUND = "VIDEO_NOT_FOUND"
	const val VIDEO_NOT_READY = "VIDEO_NOT_READY"
	const val UNAUTHORIZED = "UNAUTHORIZED"
	const val FORBIDDEN = "FORBIDDEN"
	const val NOT_FOUND = "NOT_FOUND"
	const val METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED"
	const val INTERNAL_ERROR = "INTERNAL_ERROR"

	/** Status que nenhum código acima descreve (por exemplo, um 4xx fora do padrão). */
	const val REQUEST_ERROR = "REQUEST_ERROR"
}
