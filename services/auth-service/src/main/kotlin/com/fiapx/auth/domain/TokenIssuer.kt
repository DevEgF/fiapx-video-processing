package com.fiapx.auth.domain

/** Token de acesso emitido no login e o número de segundos até ele vencer. */
data class AccessToken(val value: String, val expiresInSeconds: Long)

/** Porta de emissão do token de acesso. */
interface TokenIssuer {

	fun issue(user: User): AccessToken
}
