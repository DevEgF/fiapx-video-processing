package com.fiapx.auth.presentation

/** Corpo de toda resposta de erro: `{code, message}`, com a mensagem em português. */
data class ErrorResponse(val code: String, val message: String)

/** Códigos do contrato (seção 3.2) e o do erro inesperado. */
object ErrorCodes {
	const val VALIDATION_ERROR = "VALIDATION_ERROR"
	const val EMAIL_ALREADY_REGISTERED = "EMAIL_ALREADY_REGISTERED"
	const val INVALID_CREDENTIALS = "INVALID_CREDENTIALS"
	const val INTERNAL_ERROR = "INTERNAL_ERROR"
}
