package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.domain.ProcessingFailed
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Lê o `video.processing.failed` de `video.notification` (contrato 3.4). Rígido: a mensagem rejeitada não se perde (a fila
 * tem DLX) e um destinatário ou um campo defeituoso nunca deve virar e-mail. Todos os campos do contrato são exigidos;
 * `videoId` e `userId` em UUID canônico; `userEmail` um único endereço plausível (sem vírgula, espaço nem quebra de linha).
 * Chaves a mais são ignoradas.
 */
open class ProcessingFailedParser(private val jsonMapper: JsonMapper) {

	open fun parse(body: ByteArray): ProcessingFailed {
		val fields = MessageFields.of(jsonMapper, body)
		val email = fields.text("userEmail", MAX_EMAIL_LENGTH)
		if (!EMAIL.matches(email)) throw MalformedMessageException("campo userEmail não é um endereço de e-mail único e válido")
		val occurredAt = fields.text("occurredAt").let {
			try {
				Instant.parse(it)
			} catch (failure: DateTimeParseException) {
				throw MalformedMessageException("campo occurredAt não é uma data ISO-8601", failure)
			}
		}
		return ProcessingFailed(
			eventId = fields.uuid("eventId"),
			occurredAt = occurredAt,
			videoId = fields.uuid("videoId"),
			userId = fields.uuid("userId"),
			userEmail = email,
			originalFilename = fields.text("originalFilename", MAX_FILENAME_LENGTH),
			reason = fields.text("reason", MAX_REASON_LENGTH),
		)
	}

	private companion object {
		/** Tamanhos das colunas de origem: `notifications.recipient`, `videos.original_filename` e `videos.error_message`. */
		const val MAX_EMAIL_LENGTH = 254
		const val MAX_FILENAME_LENGTH = 255
		const val MAX_REASON_LENGTH = 500

		// A mesma regra do cadastro (auth-service): parte local sem espaço, vírgula nem arroba; domínio com ponto.
		val EMAIL = Regex(
			"^[A-Za-z0-9._%+'-]+@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+$",
		)
	}
}
