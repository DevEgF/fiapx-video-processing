package com.fiapx.notification.infrastructure.messaging

import jakarta.mail.AuthenticationFailedException
import jakarta.mail.MessagingException
import jakarta.mail.SendFailedException
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException
import org.eclipse.angus.mail.smtp.SMTPSendFailedException
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.RecoverableDataAccessException
import org.springframework.dao.TransientDataAccessException
import org.springframework.mail.MailAuthenticationException
import org.springframework.mail.MailSendException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.TransactionTimedOutException
import java.io.IOException

/**
 * O que outra tentativa pode resolver: banco fora, conexão perdida ou tempo esgotado, e, no e-mail, servidor inalcançável,
 * conexão interrompida ou recusa temporária (resposta SMTP 4xx). Falha de autenticação e endereço recusado (5xx) não são:
 * repetir não conserta. A causa pode vir embrulhada; a lista é estreita de propósito.
 */
internal object TransientFailures {

	fun isTransient(failure: Throwable): Boolean {
		val chain = chainOf(failure)
		if (chain.any { it is MailAuthenticationException || it is AuthenticationFailedException }) return false
		// Falha na etapa de conexão (o JavaMailSenderImpl embrulha a MessagingException do `connect` sem lista de mensagens
		// falhas): servidor que acabou de subir, que limita taxa ou que recusa a saudação com 4xx. Recusa de endereço (5xx)
		// é falha por mensagem e não entra aqui.
		if (chain.any { it is MailSendException && it.cause is MessagingException }) return true
		return chain.any(::isTransientLink)
	}

	private fun isTransientLink(cause: Throwable): Boolean = when (cause) {
		is TransientDataAccessException, is DataAccessResourceFailureException, is RecoverableDataAccessException,
		is CannotCreateTransactionException, is TransactionSystemException, is TransactionTimedOutException,
		-> true
		// Rede: conexão recusada, tempo esgotado, conexão derrubada no meio.
		is IOException -> true
		is jakarta.mail.MessagingException -> isTemporarySmtpReply(cause)
		else -> false
	}

	/** Só as respostas SMTP 4xx são recusas temporárias; qualquer outro defeito do servidor de e-mail não se resolve esperando. */
	private fun isTemporarySmtpReply(cause: MessagingException): Boolean = when (cause) {
		is SMTPSendFailedException -> cause.returnCode in 400..499
		is SMTPAddressFailedException -> cause.returnCode in 400..499
		is SendFailedException -> false
		else -> cause is org.eclipse.angus.mail.util.MailConnectException
	}

	/** A cadeia de causas, mais as falhas por mensagem de um [MailSendException]. */
	private fun chainOf(failure: Throwable): List<Throwable> {
		val chain = mutableListOf<Throwable>()
		fun walk(start: Throwable?) {
			var cause = start
			var depth = 0
			while (cause != null && depth++ < MAX_CAUSE_DEPTH && cause !in chain) {
				chain += cause
				if (cause is MailSendException) cause.messageExceptions.forEach { walk(it) }
				cause = cause.cause
			}
		}
		walk(failure)
		return chain
	}

	private const val MAX_CAUSE_DEPTH = 10
}
