package com.fiapx.auth.infrastructure.persistence

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.Repository
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

/**
 * Só o que o adaptador usa. Estende [Repository], e não `JpaRepository`, para não expor `save()` e
 * `saveAll()`: uma gravação por eles passaria por fora do `ON CONFLICT` e da regra de e-mail único.
 */
interface UserJpaRepository : Repository<UserEntity, UUID> {

	fun findByEmail(email: String): UserEntity?

	/**
	 * Insere só se o e-mail estiver livre e devolve quantas linhas entraram (1 ou 0). O próprio
	 * PostgreSQL decide, pela restrição única: na corrida entre dois cadastros, o segundo espera o
	 * primeiro e não insere nada, sem exceção nem erro no log.
	 */
	@Transactional
	@Modifying
	@Query(
		nativeQuery = true,
		value = """
			INSERT INTO users (id, name, email, password_hash, created_at)
			VALUES (:id, :name, :email, :passwordHash, :createdAt)
			ON CONFLICT (email) DO NOTHING
		""",
	)
	fun insertIfEmailAvailable(
		@Param("id") id: UUID,
		@Param("name") name: String,
		@Param("email") email: String,
		@Param("passwordHash") passwordHash: String,
		@Param("createdAt") createdAt: Instant,
	): Int
}
