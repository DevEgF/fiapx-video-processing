package com.fiapx.auth.infrastructure.persistence

import com.fiapx.auth.domain.User
import com.fiapx.auth.domain.UserRepository

/** Adaptador da porta [UserRepository] sobre o Spring Data JPA (declarado em `WiringConfiguration`). */
class UserRepositoryAdapter(private val jpa: UserJpaRepository) : UserRepository {

	override fun addIfEmailAvailable(user: User): Boolean =
		jpa.insertIfEmailAvailable(user.id, user.name, user.email, user.passwordHash, user.createdAt) == 1

	override fun findByEmail(email: String): User? = jpa.findByEmail(email)?.toDomain()
}
