package com.fiapx.notification.infrastructure

import com.fiapx.notification.application.FailureEmailComposer
import com.fiapx.notification.application.NotificationMetrics
import com.fiapx.notification.application.NotifyFailureUseCase
import com.fiapx.notification.domain.EmailSender
import com.fiapx.notification.domain.NotificationRepository
import com.fiapx.notification.infrastructure.mail.MailProperties
import com.fiapx.notification.infrastructure.mail.SmtpEmailSender
import com.fiapx.notification.infrastructure.messaging.ConsumerErrorHandler
import com.fiapx.notification.infrastructure.messaging.FailureNotificationListener
import com.fiapx.notification.infrastructure.messaging.MessageRetry
import com.fiapx.notification.infrastructure.messaging.MessagingProperties
import com.fiapx.notification.infrastructure.messaging.ProcessingFailedParser
import com.fiapx.notification.infrastructure.metrics.MicrometerNotificationMetrics
import com.fiapx.notification.infrastructure.persistence.JdbcNotificationRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.amqp.rabbit.config.ContainerCustomizer
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.ZoneId

/**
 * Liga cada porta do domínio ao seu adaptador e monta os casos de uso, tudo como `@Bean`, num só lugar. Domínio, aplicação
 * e adaptadores não têm anotação de componente do Spring.
 *
 * O serviço não declara exchanges, filas nem bindings: a topologia do RabbitMQ é da infraestrutura. Consome `video.notification`
 * (`@RabbitListener` em `infrastructure/messaging`); com o broker fora do ar o serviço sobe e o consumidor reconecta sozinho.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MailProperties::class, MessagingProperties::class)
class WiringConfiguration {

	@Bean
	fun clock(): Clock = Clock.systemUTC()

	@Bean
	fun notificationRepository(jdbc: JdbcClient, transactions: TransactionTemplate, messaging: MessagingProperties): NotificationRepository =
		JdbcNotificationRepository(jdbc, transactions, messaging.recordDelays)

	@Bean
	fun emailSender(mailSender: JavaMailSender, properties: MailProperties): EmailSender =
		SmtpEmailSender(mailSender, properties.from)

	@Bean
	fun failureEmailComposer(properties: MailProperties) = FailureEmailComposer(ZoneId.of(properties.zone))

	@Bean
	fun notificationMetrics(registry: MeterRegistry): NotificationMetrics = MicrometerNotificationMetrics(registry)

	@Bean
	fun notifyFailureUseCase(
		notifications: NotificationRepository,
		composer: FailureEmailComposer,
		sender: EmailSender,
		clock: Clock,
		metrics: NotificationMetrics,
	) = NotifyFailureUseCase(notifications, composer, sender, clock, metrics)

	@Bean
	fun messageRetry(properties: MessagingProperties) = MessageRetry(properties.retryDelays)

	@Bean
	fun processingFailedParser(jsonMapper: JsonMapper) = ProcessingFailedParser(jsonMapper)

	@Bean
	fun failureNotificationListener(parser: ProcessingFailedParser, useCase: NotifyFailureUseCase, retry: MessageRetry) =
		FailureNotificationListener(parser, useCase, retry)

	/**
	 * O consumidor decide sozinho o destino de cada mensagem (confirmar, rejeitar sem voltar à fila, devolver à fila) e já
	 * registra o motivo; o [ConsumerErrorHandler] só fala quando uma exceção inesperada escapa (ERROR, e a mensagem é
	 * rejeitada, pois `default-requeue-rejected=false`).
	 */
	@Bean
	fun listenerContainerCustomizer(): ContainerCustomizer<SimpleMessageListenerContainer> =
		ContainerCustomizer { it.setErrorHandler(ConsumerErrorHandler()) }
}
