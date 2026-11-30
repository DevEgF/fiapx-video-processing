package com.fiapx.video.infrastructure

import com.fiapx.video.application.GetVideoUseCase
import com.fiapx.video.application.ListVideosUseCase
import com.fiapx.video.application.OutboxRelay
import com.fiapx.video.application.UploadVideoUseCase
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.VideoRepository
import com.fiapx.video.domain.VideoStorage
import com.fiapx.video.infrastructure.messaging.OutboxEventSerializer
import com.fiapx.video.infrastructure.messaging.OutboxProperties
import com.fiapx.video.infrastructure.messaging.OutboxScheduler
import com.fiapx.video.infrastructure.messaging.RabbitOutboxPublisher
import com.fiapx.video.infrastructure.persistence.JdbcOutboxStore
import com.fiapx.video.infrastructure.persistence.JdbcVideoRepository
import com.fiapx.video.infrastructure.security.AuthProperties
import com.fiapx.video.infrastructure.storage.S3Clients
import com.fiapx.video.infrastructure.storage.S3VideoStorage
import com.fiapx.video.infrastructure.storage.StorageProperties
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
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
 * O serviço não declara exchanges, filas nem bindings: a topologia do RabbitMQ é da infraestrutura.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(
	StorageProperties::class,
	AuthProperties::class,
	OutboxProperties::class,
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
	fun outboxPublisher(rabbitTemplate: RabbitTemplate, properties: OutboxProperties): OutboxPublisher =
		RabbitOutboxPublisher(rabbitTemplate, properties.exchange, properties.confirmTimeout)

	@Bean
	fun uploadVideoUseCase(storage: VideoStorage, videos: VideoRepository, clock: Clock, upload: UploadProperties) =
		UploadVideoUseCase(storage, videos, clock, upload.maxSize.toBytes())

	@Bean
	fun listVideosUseCase(videos: VideoRepository) = ListVideosUseCase(videos)

	@Bean
	fun getVideoUseCase(videos: VideoRepository) = GetVideoUseCase(videos)

	@Bean
	fun outboxRelay(store: OutboxStore, publisher: OutboxPublisher) = OutboxRelay(store, publisher)

	@Bean
	@ConditionalOnProperty(name = ["app.outbox.enabled"], havingValue = "true", matchIfMissing = true)
	fun outboxScheduler(relay: OutboxRelay, properties: OutboxProperties) = OutboxScheduler(relay, properties.batchSize)
}
