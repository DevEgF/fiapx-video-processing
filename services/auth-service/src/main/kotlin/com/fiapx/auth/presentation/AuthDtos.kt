package com.fiapx.auth.presentation

import java.util.UUID

// Classes comuns (não `data class`) nas requisições: o toString gerado exporia a senha num log.

class RegisterRequest(val name: String, val email: String, val password: String)

class LoginRequest(val email: String, val password: String)

/** Resposta do cadastro: nunca leva senha nem hash. */
data class UserResponse(val id: UUID, val name: String, val email: String)

data class TokenResponse(val accessToken: String, val tokenType: String, val expiresIn: Long)
