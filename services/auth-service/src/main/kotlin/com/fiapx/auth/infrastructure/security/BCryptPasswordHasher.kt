package com.fiapx.auth.infrastructure.security

import com.fiapx.auth.domain.PasswordHasher
import com.fiapx.auth.domain.UserInputRules
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder

/** Adaptador BCrypt do Spring Security. O custo padrão (10) é o de produção; os testes de unidade usam 4. */
class BCryptPasswordHasher(strength: Int = DEFAULT_STRENGTH) : PasswordHasher {

	private val encoder = BCryptPasswordEncoder(strength)

	override fun hash(rawPassword: String): String = encoder.encode(rawPassword)!!

	// O BCrypt lança exceção para senha acima de 72 bytes; uma senha assim nunca foi cadastrada.
	override fun matches(rawPassword: String, passwordHash: String): Boolean =
		!UserInputRules.exceedsBcryptLimit(rawPassword) && encoder.matches(rawPassword, passwordHash)

	private companion object {
		const val DEFAULT_STRENGTH = 10
	}
}
