package com.fiapx.auth.support

import com.fiapx.auth.domain.User
import com.fiapx.auth.domain.UserRepository
import java.util.concurrent.ConcurrentHashMap

/**
 * Repositório em memória com a mesma regra do banco: o e-mail gravado é único, comparado
 * exatamente como chega (quem normaliza é o caso de uso, não o repositório).
 */
class InMemoryUserRepository : UserRepository {

	private val usersByEmail = ConcurrentHashMap<String, User>()

	override fun addIfEmailAvailable(user: User): Boolean = usersByEmail.putIfAbsent(user.email, user) == null

	override fun findByEmail(email: String): User? = usersByEmail[email]

	fun all(): Collection<User> = usersByEmail.values
}
