package com.fiapx.video.infrastructure

import com.fiapx.video.application.DownloadVideoUseCase
import com.fiapx.video.application.FailExhaustedVideoUseCase
import com.fiapx.video.application.GetVideoUseCase
import com.fiapx.video.application.ListVideosUseCase
import com.fiapx.video.application.OutboxRelay
import com.fiapx.video.application.UploadAdmission
import com.fiapx.video.application.UploadMetrics
import com.fiapx.video.application.UpdateVideoStatusUseCase
import com.fiapx.video.application.UploadVideoUseCase
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStorage
import com.fiapx.video.infrastructure.messaging.ConsumerErrorHandler
import com.fiapx.video.infrastructure.metrics.MicrometerUploadMetrics
import com.fiapx.video.infrastructure.metrics.OutboxPendingMetric
import com.fiapx.video.infrastructure.messaging.DeadLetterListener
import com.fiapx.video.infrastructure.messaging.DeadLetterParser
import com.fiapx.video.infrastructure.messaging.MessageRetry
import com.fiapx.video.infrastructure.messaging.MessagingProperties
import com.fiapx.video.infrastructure.messaging.OutboxEventSerializer
import com.fiapx.video.infrastructure.messaging.OutboxProperties
import com.fiapx.video.infrastructure.messaging.OutboxScheduler
import com.fiapx.video.infrastructure.messaging.RabbitOutboxPublisher
import com.fiapx.video.infrastructure.messaging.StatusEventParser
import com.fiapx.video.infrastructure.messaging.StatusEventsListener
import com.fiapx.video.infrastructure.persistence.JdbcOutboxStore
import com.fiapx.video.infrastructure.persistence.JdbcVideoRepository
import com.fiapx.video.infrastructure.security.AuthProperties
import com.fiapx.video.infrastructure.storage.S3Clients
import com.fiapx.video.infrastructure.storage.S3VideoStorage
import com.fiapx.video.infrastructure.storage.StorageProperties
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.config.ContainerCustomizer
import org.springframework.amqp.rabbit.connection.ConnectionFactory
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.SchedulingConfigurer
import org.springframework.transaction.support.TransactionTemplate
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * Liga cada porta do domínio ao seu adaptador e monta os casos de uso, tudo como `@Bean`, num só
 * lugar. Domínio, aplicação e adaptadores não têm anotação de componente do Spring; anotação fica só
 * no que é do próprio Spring (controllers, `@RestControllerAdvice`, `@ConfigurationProperties`,
 * configurações).
 *
 * O serviço não declara exchanges, filas nem bindings: a topologia do RabbitMQ é da infraestrutura. Consome `video.status`
 * e `video.process.dlq` (`@RabbitListener` nas classes de `infrastructure/messaging`); com o broker fora do ar o serviço sobe
 * e os consumidores reconectam sozinhos quando ele volta.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(
	StorageProperties::class,
	AuthProperties::class,
	OutboxProperties::class,
	MessagingProperties::class,
	UploadProperties::class,
)
class WiringConfiguration {

	@Bean
	fun clock(): Clock = Clock.systemUTC()

	// destroyMethod padrão ("(inferred)") fecha o cliente S3 ao encerrar o contexto.
	@Bean
	fun s3Client(properties: StorageProperties): S3Client = S3Clients.create(properties)

	@Bean
	fun videoStorage(s3Client: S3Client, properties: StorageProperties): VideoStorage = S3VideoStorage(s3Client, properties.bucket)

	@Bean
	fun outboxEventSerializer(jsonMapper: JsonMapper) = OutboxEventSerializer(jsonMapper)

	@Bean
	fun videoRepository(jdbc: JdbcClient, transactions: TransactionTemplate, serializer: OutboxEventSerializer): VideoRepository =
		JdbcVideoRepository(jdbc, transactions, serializer)

	@Bean
	fun outboxStore(jdbc: JdbcClient, transactions: TransactionTemplate, clock: Clock): OutboxStore =
		JdbcOutboxStore(jdbc, transactions, clock)

	@Bean
	fun outboxPublisher(outboxRabbitTemplate: RabbitTemplate, properties: OutboxProperties): OutboxPublisher =
		RabbitOutboxPublisher(outboxRabbitTemplate, properties.exchange, properties.confirmTimeout)

	/**
	 * O template do outbox é só dele (o do Boot recua quando já existe um). `mandatory` liga a devolução por falta
	 * de rota; a confirmação correlacionada vem da conexão (`spring.rabbitmq.publisher-confirm-type`). A devolução
	 * chega a quem publica pelo `CorrelationData`; o callback existe para o Spring AMQP não registrar "Returned
	 * message but no callback available" a cada mensagem sem rota (o relé já registra a falha).
	 */
	@Bean
	fun outboxRabbitTemplate(connectionFactory: ConnectionFactory): RabbitTemplate = RabbitTemplate(connectionFactory).apply {
		setMandatory(true)
		setReturnsCallback { returned ->
			log.debug("outbox.returned replyCode={} replyText={} routingKey={}", returned.replyCode, returned.replyText, returned.routingKey)
		}
	}

	@Bean
	fun uploadAdmission(upload: UploadProperties) = UploadAdmission(upload.maxInFlightBytes.toBytes())

	@Bean
	fun uploadMetrics(registry: MeterRegistry): UploadMetrics = MicrometerUploadMetrics(registry)

	/** O Boot liga todo `MeterBinder` ao registro; o medidor lê o banco em segundo plano, nunca na coleta. */
	@Bean
	fun outboxPendingMetric(jdbc: JdbcClient) = OutboxPendingMetric(jdbc)

	@Bean
	fun uploadVideoUseCase(storage: VideoStorage, videos: VideoRepository, clock: Clock, upload: UploadProperties, metrics: UploadMetrics) =
		UploadVideoUseCase(storage, videos, clock, upload.maxSize.toBytes(), metrics = metrics)

	@Bean
	fun listVideosUseCase(videos: VideoRepository) = ListVideosUseCase(videos)

	@Bean
	fun getVideoUseCase(videos: VideoRepository) = GetVideoUseCase(videos)

	@Bean
	fun downloadVideoUseCase(videos: VideoRepository, storage: VideoStorage) = DownloadVideoUseCase(videos, storage)

	@Bean
	fun updateVideoStatusUseCase(videos: VideoRepository, clock: Clock) = UpdateVideoStatusUseCase(videos, clock)

	@Bean
	fun failExhaustedVideoUseCase(videos: VideoRepository, clock: Clock) = FailExhaustedVideoUseCase(videos, clock)

	@Bean
	fun messageRetry(properties: MessagingProperties) =
		MessageRetry(properties.retryAttempts, properties.retryInitialDelay, properties.retryMaxDelay)

	@Bean
	fun statusEventsListener(jsonMapper: JsonMapper, useCase: UpdateVideoStatusUseCase, retry: MessageRetry) =
		StatusEventsListener(StatusEventParser(jsonMapper), useCase, retry)

	@Bean
	fun deadLetterListener(jsonMapper: JsonMapper, useCase: FailExhaustedVideoUseCase, retry: MessageRetry) =
		DeadLetterListener(DeadLetterParser(jsonMapper), useCase, retry)

	/**
	 * Os consumidores decidem sozinhos o destino de cada mensagem (confirmar, rejeitar sem voltar à fila, devolver à fila) e
	 * já registram o motivo; o [ConsumerErrorHandler] só fala quando uma exceção inesperada escapa (ERROR, e a mensagem é
	 * rejeitada, pois `default-requeue-rejected=false`).
	 */
	@Bean
	fun listenerContainerCustomizer(): ContainerCustomizer<SimpleMessageListenerContainer> =
		ContainerCustomizer { it.setErrorHandler(ConsumerErrorHandler()) }

	@Bean
	fun outboxRelay(store: OutboxStore, publisher: OutboxPublisher) = OutboxRelay(store, publisher)

	/** Registra o relé com o intervalo de [OutboxProperties.pollInterval]: a única fonte do valor. */
	@Bean
	@ConditionalOnProperty(name = ["app.outbox.enabled"], havingValue = "true", matchIfMissing = true)
	fun outboxSchedulingConfigurer(relay: OutboxRelay, properties: OutboxProperties): SchedulingConfigurer {
		val scheduler = OutboxScheduler(relay, properties.batchSize)
		return SchedulingConfigurer { it.addFixedDelayTask(scheduler::poll, properties.pollInterval) }
	}

	private companion object {
		val log = LoggerFactory.getLogger(WiringConfiguration::class.java)
	}
}
