package com.fiapx.notification.support

import com.icegreen.greenmail.util.GreenMail
import com.icegreen.greenmail.util.ServerSetup
import jakarta.mail.internet.MimeMessage
import java.net.ServerSocket

/**
 * Servidor SMTP real dentro do teste (GreenMail), numa porta fixa para poder ser parado e religado (o servidor de e-mail
 * que cai e volta). Um por JVM; os testes filtram os e-mails recebidos pelo destinatário, que é único em cada teste.
 */
class SmtpServer {

	val port: Int = ServerSocket(0).use { it.localPort }

	private val greenMail = GreenMail(ServerSetup(port, "127.0.0.1", ServerSetup.PROTOCOL_SMTP))

	fun start() = greenMail.start()

	/** Para o servidor: conexões novas são recusadas até [start]. */
	fun stop() = greenMail.stop()

	/** Os e-mails recebidos para [recipient]. */
	fun receivedBy(recipient: String): List<MimeMessage> =
		greenMail.receivedMessages.filter { message -> message.allRecipients.any { it.toString() == recipient } }

	/** Espera até [count] e-mails para [recipient] e devolve os recebidos até então (pode ser menos, no tempo-limite). */
	fun await(recipient: String, count: Int = 1, timeoutMillis: Long = 30_000): List<MimeMessage> {
		val deadline = System.currentTimeMillis() + timeoutMillis
		while (receivedBy(recipient).size < count && System.currentTimeMillis() < deadline) Thread.sleep(50)
		return receivedBy(recipient)
	}
}
