package com.fiapx.notification.application

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.domain.ProcessingFailed
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Monta o e-mail de falha de processamento. Função pura: sem relógio nem E/S, a data vem do evento.
 *
 * O nome do arquivo e o motivo são dados de fora: entram só depois de tirar quebras de linha, caracteres de controle e de
 * formato (nenhum valor do evento cria cabeçalho novo); no assunto o nome ainda é cortado em [SUBJECT_FILENAME_MAX] caracteres.
 */
class FailureEmailComposer(zone: ZoneId = ZoneId.of(DEFAULT_ZONE)) {

	private val dateFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm").withZone(zone)

	fun compose(event: ProcessingFailed): EmailMessage {
		val filename = singleLine(event.originalFilename).ifEmpty { NO_NAME }
		val subjectName = filename.codePointSlice(SUBJECT_FILENAME_MAX)
		val reason = singleLine(event.reason).ifEmpty { NO_REASON }
		val body = buildString {
			append("Olá,\n\n")
			append("Não foi possível processar o vídeo \"").append(filename).append("\".\n\n")
			append("Arquivo: ").append(filename).append('\n')
			append("Motivo: ").append(reason).append('\n')
			append("Data: ").append(dateFormat.format(event.occurredAt)).append("\n\n")
			append("Você pode enviar o vídeo novamente. Se o problema continuar, tente com outro arquivo.\n")
		}
		return EmailMessage(event.userEmail, "$SUBJECT_PREFIX$subjectName", body)
	}

	/** Uma só linha: controle, formato e separadores de linha viram espaço; espaços repetidos viram um. */
	private fun singleLine(text: String): String {
		val out = StringBuilder(text.length)
		var pendingSpace = false
		text.codePoints().forEach { cp ->
			if (isInvisibleOrBreaking(cp)) {
				pendingSpace = out.isNotEmpty()
			} else {
				if (pendingSpace) out.append(' ')
				pendingSpace = false
				out.appendCodePoint(cp)
			}
		}
		return out.toString()
	}

	private fun isInvisibleOrBreaking(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
		Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR,
		Character.SPACE_SEPARATOR, Character.UNASSIGNED, Character.SURROGATE, Character.PRIVATE_USE,
		-> true
		else -> false
	}

	private fun String.codePointSlice(max: Int): String =
		if (codePointCount(0, length) <= max) this else substring(0, offsetByCodePoints(0, max)).trimEnd()

	companion object {
		const val DEFAULT_ZONE = "America/Sao_Paulo"
		const val SUBJECT_PREFIX = "Falha ao processar o vídeo "
		const val SUBJECT_FILENAME_MAX = 100
		private const val NO_NAME = "(sem nome)"
		private const val NO_REASON = "não informado"
	}
}
