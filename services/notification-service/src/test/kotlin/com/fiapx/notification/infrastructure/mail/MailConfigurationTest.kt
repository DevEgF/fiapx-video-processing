package com.fiapx.notification.infrastructure.mail

import org.junit.jupiter.api.Test
import org.springframework.boot.autoconfigure.AutoConfigurations
import org.springframework.boot.mail.autoconfigure.MailSenderAutoConfiguration
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.core.env.StandardEnvironment
import org.springframework.core.env.SystemEnvironmentPropertySource
import org.springframework.mail.javamail.JavaMailSenderImpl
import kotlin.test.assertEquals

/**
 * A configuração do servidor de e-mail por variáveis de ambiente, como o ConfigMap faz: as mesmas variáveis do comentário do
 * ConfigMap (servidor real com autenticação e STARTTLS) e os tempos-limite de 5 s do `application.properties`.
 */
class MailConfigurationTest {

	private val runner = ApplicationContextRunner()
		.withConfiguration(AutoConfigurations.of(MailSenderAutoConfiguration::class.java))
		// O application.properties de verdade (onde estão os tempos-limite).
		.withInitializer(ConfigDataApplicationContextInitializer())
		.withInitializer { context ->
			val environment = context.environment as StandardEnvironment
			environment.propertySources.addFirst(
				SystemEnvironmentPropertySource(
					"systemEnvironment",
					mapOf(
						"SPRING_MAIL_HOST" to "smtp.exemplo.test",
						"SPRING_MAIL_PORT" to "587",
						"SPRING_MAIL_USERNAME" to "usuario-do-provedor",
						"SPRING_MAIL_PROPERTIES_MAIL_SMTP_AUTH" to "true",
						"SPRING_MAIL_PROPERTIES_MAIL_SMTP_STARTTLS_ENABLE" to "true",
					),
				),
			)
		}

	@Test
	fun `the environment variables of the config map reach the mail sender`() {
		runner.run { context ->
			val sender = context.getBean(JavaMailSenderImpl::class.java)
			assertEquals("smtp.exemplo.test", sender.host)
			assertEquals(587, sender.port)
			assertEquals("usuario-do-provedor", sender.username)
			assertEquals("true", sender.javaMailProperties.getProperty("mail.smtp.auth"))
			assertEquals("true", sender.javaMailProperties.getProperty("mail.smtp.starttls.enable"))
		}
	}

	@Test
	fun `the connection, read and write timeouts are 5 seconds`() {
		runner.run { context ->
			val properties = context.getBean(JavaMailSenderImpl::class.java).javaMailProperties
			assertEquals("5000", properties.getProperty("mail.smtp.connectiontimeout"))
			assertEquals("5000", properties.getProperty("mail.smtp.timeout"))
			assertEquals("5000", properties.getProperty("mail.smtp.writetimeout"))
		}
	}
}
