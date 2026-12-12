package com.fiapx.auth.infrastructure.persistence

import com.fiapx.auth.domain.User
import com.fiapx.auth.domain.UserRepository
import com.fiapx.auth.support.IntegrationTest
import com.fiapx.auth.support.TestData
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserRepositoryIT : IntegrationTest() {

	@Autowired
	private lateinit var users: UserRepository

	@Autowired
	private lateinit var jdbc: JdbcClient

	@Test
	fun `Flyway creates the users table with the columns of the contract`() {
		val columns = jdbc.sql(
			"""
			SELECT column_name, data_type, character_maximum_length, is_nullable
			FROM information_schema.columns
			WHERE table_schema = 'public' AND table_name = 'users'
			""".trimIndent(),
		).query { rs, _ ->
			rs.getString("column_name") to listOf(rs.getString("data_type"), rs.getString("character_maximum_length"), rs.getString("is_nullable"))
		}.list().toMap()

		assertEquals(
			mapOf(
				"id" to listOf("uuid", null, "NO"),
				"name" to listOf("character varying", "120", "NO"),
				"email" to listOf("character varying", "254", "NO"),
				"password_hash" to listOf("character varying", "100", "NO"),
				"created_at" to listOf("timestamp with time zone", null, "NO"),
			),
			columns,
		)
		val migrations = jdbc.sql("SELECT version FROM flyway_schema_history WHERE success").query(String::class.java).list()
		assertEquals(listOf("1"), migrations)
	}

	@Test
	fun `the database itself refuses a second row with the same e-mail`() {
		val email = TestData.uniqueEmail()
		insertRow(email)

		assertFailsWith<DuplicateKeyException> { insertRow(email) }
	}

	@Test
	fun `the database refuses an e-mail that is not in lower case`() {
		assertFailsWith<DataIntegrityViolationException> { insertRow(TestData.uniqueEmail().uppercase()) }
	}

	@Test
	fun `the adapter stores and finds a user, and reports a taken e-mail as unavailable`() {
		val user = newUser(TestData.uniqueEmail())

		assertTrue(users.addIfEmailAvailable(user))
		assertEquals(user, users.findByEmail(user.email))

		val sameEmail = newUser(user.email)
		assertFalse(users.addIfEmailAvailable(sameEmail))
		assertEquals(user, users.findByEmail(user.email), "o primeiro cadastro continua valendo")
		assertNull(users.findByEmail(TestData.uniqueEmail()))
	}

	private fun newUser(email: String) = User(
		id = UUID.randomUUID(),
		name = "Ana",
		email = email,
		passwordHash = TestData.randomPassword(60),
		createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS),
	)

	private fun insertRow(email: String) {
		jdbc.sql("INSERT INTO users (id, name, email, password_hash, created_at) VALUES (:id, 'Ana', :email, :hash, now())")
			.param("id", UUID.randomUUID())
			.param("email", email)
			.param("hash", TestData.randomPassword(60))
			.update()
	}
}
