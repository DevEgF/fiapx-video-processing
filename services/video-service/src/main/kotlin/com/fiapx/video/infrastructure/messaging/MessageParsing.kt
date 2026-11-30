package com.fiapx.video.infrastructure.messaging

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.DateTimeException
import java.time.Instant
import java.util.UUID

/** A mensagem não é a que o consumidor espera; entregá-la de novo não muda nada, então ela não volta à fila. */
class MalformedMessageException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/** Leitura dos campos de um corpo JSON; qualquer defeito é [MalformedMessageException]. */
internal class MessageFields private constructor(private val root: JsonNode) {

	fun uuid(field: String): UUID {
		val value = text(field)
		val uuid = try {
			UUID.fromString(value)
		} catch (failure: IllegalArgumentException) {
			throw MalformedMessageException("campo $field não é um UUID", failure)
		}
		// Só a forma canônica (8-4-4-4-12): UUID.fromString aceita também `1-2-3-4-5`.
		if (!uuid.toString().equals(value, ignoreCase = true)) throw MalformedMessageException("campo $field não é um UUID canônico")
		return uuid
	}

	fun text(field: String, maxLength: Int = Int.MAX_VALUE): String {
		val node = root.get(field)
		if (node == null || !node.isString || node.stringValue().isBlank()) throw MalformedMessageException("campo ausente ou vazio: $field")
		if (node.stringValue().length > maxLength) throw MalformedMessageException("campo $field maior que $maxLength caracteres")
		return node.stringValue()
	}

	fun instant(field: String): Instant = try {
		Instant.parse(text(field))
	} catch (failure: DateTimeException) {
		throw MalformedMessageException("campo $field não é uma data ISO-8601", failure)
	}

	fun int(field: String): Int {
		val node = root.get(field)
		if (node == null || !node.isIntegralNumber || !node.canConvertToInt() || node.intValue() < 0) {
			throw MalformedMessageException("campo $field ausente ou não é um inteiro não negativo")
		}
		return node.intValue()
	}

	fun long(field: String): Long {
		val node = root.get(field)
		if (node == null || !node.isIntegralNumber || !node.canConvertToLong() || node.longValue() < 0) {
			throw MalformedMessageException("campo $field ausente ou não é um inteiro não negativo")
		}
		return node.longValue()
	}

	companion object {
		fun of(jsonMapper: JsonMapper, body: ByteArray): MessageFields {
			val root = try {
				jsonMapper.readTree(body)
			} catch (failure: JacksonException) {
				throw MalformedMessageException("o corpo não é JSON", failure)
			}
			if (root == null || !root.isObject) throw MalformedMessageException("o corpo não é um objeto JSON")
			return MessageFields(root)
		}
	}
}
