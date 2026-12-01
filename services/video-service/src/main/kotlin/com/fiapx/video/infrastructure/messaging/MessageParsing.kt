package com.fiapx.video.infrastructure.messaging

import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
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

	/** O UUID do campo, ou `null` se ausente ou inválido (campo só de diagnóstico). */
	fun optionalUuid(field: String): UUID? = try {
		uuid(field)
	} catch (_: MalformedMessageException) {
		null
	}

	/** O texto do campo, ou `null` se ausente, em branco ou de outro tipo. */
	fun optionalText(field: String): String? = root.get(field)?.takeIf { it.isString && it.stringValue().isNotBlank() }?.stringValue()

	fun text(field: String, maxLength: Int = Int.MAX_VALUE): String {
		val node = root.get(field)
		if (node == null || !node.isString || node.stringValue().isBlank()) throw MalformedMessageException("campo ausente ou vazio: $field")
		if (node.stringValue().length > maxLength) throw MalformedMessageException("campo $field maior que $maxLength caracteres")
		return node.stringValue()
	}

	fun int(field: String): Int {
		val node = root.get(field)
		if (node == null || !node.isIntegralNumber || !node.canConvertToInt() || node.intValue() < 0) {
			throw MalformedMessageException("campo $field ausente ou não é um inteiro não negativo")
		}
		return node.intValue()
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
