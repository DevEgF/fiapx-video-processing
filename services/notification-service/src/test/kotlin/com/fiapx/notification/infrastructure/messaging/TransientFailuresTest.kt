package com.fiapx.notification.infrastructure.messaging

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.infrastructure.mail.SmtpEmailSender
import com.fiapx.notification.support.StubSmtpServer
import org.junit.jupiter.api.assertThrows
import org.springframework.mail.javamail.JavaMailSenderImpl
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.MessagingException
import jakarta.mail.SendFailedException
import jakarta.mail.internet.InternetAddress
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException
import org.eclipse.angus.mail.smtp.SMTPSendFailedException
import org.eclipse.angus.mail.util.MailConnectException
import org.junit.jupiter.api.Test
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.dao.QueryTimeoutException
import org.springframework.mail.MailAuthenticationException
import org.springframework.mail.MailParseException
import org.springframework.mail.MailSendException
import org.springframework.transaction.CannotCreateTransactionException
import org.springframework.transaction.TransactionSystemException
import org.springframework.transaction.TransactionTimedOutException
import java.net.ConnectException
import java.net.SocketTimeoutException
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** O que é transitório (outra tentativa pode resolver) e o que não é, para o banco e para o servidor de e-mail. */
class TransientFailuresTest {

	private val address = InternetAddress("ana@example.com")

	private fun sendFailure(vararg causes: Exception) =
		MailSendException("falhou", null, causes.withIndex().associate { (index, cause) -> "mensagem$index" to cause })

	@Test
	fun `database failures that a retry can fix are transient`() {
		assertTrue(TransientFailures.isTransient(DataAccessResourceFailureException("banco fora")))
		assertTrue(TransientFailures.isTransient(QueryTimeoutException("lento")))
		assertTrue(TransientFailures.isTransient(CannotCreateTransactionException("sem conexão")))
		assertTrue(TransientFailures.isTransient(TransactionSystemException("commit falhou")))
		assertTrue(TransientFailures.isTransient(TransactionTimedOutException("tempo")))
	}

	@Test
	fun `a mail server that is down, unreachable or silent is transient`() {
		assertTrue(TransientFailures.isTransient(MailSendException("conexão", ConnectException("Connection refused"))))
		assertTrue(TransientFailures.isTransient(MailSendException("lento", SocketTimeoutException("Read timed out"))))
		assertTrue(TransientFailures.isTransient(MailSendException("conexão", MailConnectException(org.eclipse.angus.mail.util.SocketConnectException("recusado", ConnectException(), "127.0.0.1", 25, 5000)))))
		assertTrue(TransientFailures.isTransient(sendFailure(MessagingException("falha", java.io.IOException("Broken pipe")))))
	}

	@Test
	fun `a temporary SMTP refusal (4xx) is transient`() {
		assertTrue(TransientFailures.isTransient(sendFailure(SMTPSendFailedException("DATA", 451, "tente depois", null, null, null, null))))
		assertTrue(TransientFailures.isTransient(sendFailure(SMTPAddressFailedException(address, "RCPT TO", 450, "caixa ocupada"))))
	}

	@Test
	fun `a permanent SMTP refusal (5xx) or a refused address is not transient`() {
		assertFalse(TransientFailures.isTransient(sendFailure(SMTPSendFailedException("DATA", 554, "recusado", null, null, null, null))))
		assertFalse(TransientFailures.isTransient(sendFailure(SMTPAddressFailedException(address, "RCPT TO", 550, "não existe"))))
		assertFalse(TransientFailures.isTransient(sendFailure(SendFailedException("endereço inválido"))))
	}

	@Test
	fun `a server that refuses the greeting with 421 is transient, as is one that just started`() {
		val failure = StubSmtpServer("421 4.3.2 Service not available").use { server ->
			val sender = SmtpEmailSender(
				JavaMailSenderImpl().apply { host = "127.0.0.1"; port = server.port },
				"nao-responda@fiapx.local",
			)
			assertThrows<MailSendException> { sender.send(EmailMessage("ana@example.com", "assunto", "corpo")) }
		}

		assertTrue(TransientFailures.isTransient(failure), failure.toString())
	}

	@Test
	fun `an authentication failure is not transient, even when wrapped`() {
		assertFalse(TransientFailures.isTransient(MailAuthenticationException(AuthenticationFailedException("535 credenciais"))))
		assertFalse(TransientFailures.isTransient(MailAuthenticationException("recusado")))
	}

	@Test
	fun `a message that cannot be built, or any other error, is not transient`() {
		assertFalse(TransientFailures.isTransient(MailParseException("endereço malformado")))
		assertFalse(TransientFailures.isTransient(IllegalStateException("defeito")))
		assertFalse(TransientFailures.isTransient(MessagingException("sem causa")))
	}

	@Test
	fun `a cause cycle does not loop`() {
		val first = RuntimeException("a")
		val second = RuntimeException("b", first)
		first.initCause(second)

		assertFalse(TransientFailures.isTransient(first))
	}
}
