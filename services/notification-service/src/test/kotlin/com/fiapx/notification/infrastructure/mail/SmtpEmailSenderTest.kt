package com.fiapx.notification.infrastructure.mail

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.support.TestData
import com.fiapx.notification.support.TestInfrastructure
import jakarta.mail.internet.AddressException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.mail.javamail.JavaMailSenderImpl
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** O adaptador SMTP contra um servidor SMTP real (GreenMail): remetente, destinatário único, UTF-8 e texto puro. */
class SmtpEmailSenderTest {

	private val smtp = TestInfrastructure.smtp
	private val mailSender = JavaMailSenderImpl().apply {
		host = "127.0.0.1"
		port = smtp.port
		defaultEncoding = "UTF-8"
	}
	private val sender = SmtpEmailSender(mailSender, "nao-responda@fiapx.local")

	@Test
	fun `the e-mail is delivered as plain UTF-8 text from the configured sender`() {
		val to = TestData.uniqueEmail()

		sender.send(EmailMessage(to, "Falha ao processar o vídeo coração-ção.mp4", "Olá,\n\nNão foi possível: ação.\n"))

		val received = smtp.await(to).single()
		assertEquals("Falha ao processar o vídeo coração-ção.mp4", received.subject)
		assertEquals("nao-responda@fiapx.local", received.from.single().toString())
		assertEquals(true, received.contentType.startsWith("text/plain"))
		assertEquals("Olá,\n\nNão foi possível: ação.", received.content.toString().replace("\r\n", "\n").trimEnd())
	}

	@Test
	fun `a recipient with a comma or a line break is refused before anything is sent`() {
		val to = TestData.uniqueEmail()

		assertThrows<AddressException> { sender.send(EmailMessage("$to,outro@fiapx.test", "assunto", "corpo")) }
		assertThrows<AddressException> { sender.send(EmailMessage("$to\r\nBcc: outro@fiapx.test", "assunto", "corpo")) }

		assertEquals(0, smtp.receivedBy(to).size)
	}

	@Test
	fun `a subject with a line break still cannot create a header`() {
		val to = TestData.uniqueEmail()

		sender.send(EmailMessage(to, "assunto\r\nBcc: intruso@fiapx.test", "corpo"))

		val received = smtp.await(to).single()
		assertNull(received.getHeader("Bcc"))
		assertEquals(1, received.getHeader("Subject").size)
	}
}
