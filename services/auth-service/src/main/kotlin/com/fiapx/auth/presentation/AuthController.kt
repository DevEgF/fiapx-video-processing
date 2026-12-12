package com.fiapx.auth.presentation

import com.fiapx.auth.application.LoginUseCase
import com.fiapx.auth.application.RegisterUserUseCase
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** Cadastro e login. As regras de entrada ficam no domínio; erros viram resposta no [RestExceptionHandler]. */
@RestController
@RequestMapping("/auth")
class AuthController(
	private val registerUserUseCase: RegisterUserUseCase,
	private val loginUseCase: LoginUseCase,
) {

	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	fun register(@RequestBody request: RegisterRequest): UserResponse {
		val user = registerUserUseCase.register(request.name, request.email, request.password)
		return UserResponse(id = user.id, name = user.name, email = user.email)
	}

	@PostMapping("/login")
	fun login(@RequestBody request: LoginRequest): TokenResponse {
		val token = loginUseCase.login(request.email, request.password)
		return TokenResponse(accessToken = token.value, tokenType = BEARER, expiresIn = token.expiresInSeconds)
	}

	private companion object {
		const val BEARER = "Bearer"
	}
}
