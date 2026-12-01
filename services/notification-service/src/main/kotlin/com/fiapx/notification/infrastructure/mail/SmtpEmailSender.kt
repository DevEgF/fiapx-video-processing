package com.fiapx.notification.infrastructure.mail

import com.fiapx.notification.domain.EmailMessage
import com.fiapx.notification.domain.EmailSender
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper

/** Envia por SMTP (`spring.mail.*`) um e-mail de texto puro em UTF-8, do remetente [from]. */
class SmtpEmailSender(
	private val mailSender: JavaMailSender,
	private val from: String,
) : EmailSender {

	override fun send(message: EmailMessage) {
		val mime = mailSender.createMimeMessage()
		// Cada endereço é lido como um só (um valor com vírgula ou quebra de linha falha aqui, não vira cabeçalho novo).
		MimeMessageHelper(mime, false, Charsets.UTF_8.name()).apply {
			setFrom(from)
			setTo(message.to)
			setSubject(message.subject)
			setText(message.body, false)
		}
		mailSender.send(mime)
	}
}
