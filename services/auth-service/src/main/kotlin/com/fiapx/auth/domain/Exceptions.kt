package com.fiapx.auth.domain

/** Falhas de regra do serviço. As mensagens vão para o usuário, por isso em português e sem dado interno. */
sealed class AuthException(message: String) : RuntimeException(message)

class InvalidRegistrationException(val violations: List<String>) : AuthException(violations.joinToString(" "))

class EmailAlreadyRegisteredException : AuthException("Este e-mail já está cadastrado.")

/** A mesma exceção, com a mesma mensagem, para e-mail inexistente e para senha errada. */
class InvalidCredentialsException : AuthException("E-mail ou senha inválidos.")
