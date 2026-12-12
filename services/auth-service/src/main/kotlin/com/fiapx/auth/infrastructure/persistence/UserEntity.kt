package com.fiapx.auth.infrastructure.persistence

import com.fiapx.auth.domain.User
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/** Mapeamento JPA da tabela `users` (o esquema é do Flyway, `db/migration`; o Hibernate só valida). */
@Entity
@Table(name = "users")
class UserEntity(
	@Id
	@Column(nullable = false, updatable = false)
	var id: UUID? = null,
	@Column(nullable = false, length = 120)
	var name: String = "",
	@Column(nullable = false, length = 254)
	var email: String = "",
	@Column(name = "password_hash", nullable = false, length = 100)
	var passwordHash: String = "",
	@Column(name = "created_at", nullable = false, updatable = false)
	var createdAt: Instant = Instant.EPOCH,
) {

	fun toDomain(): User = User(
		id = checkNotNull(id) { "usuário sem id" },
		name = name,
		email = email,
		passwordHash = passwordHash,
		createdAt = createdAt,
	)
}
