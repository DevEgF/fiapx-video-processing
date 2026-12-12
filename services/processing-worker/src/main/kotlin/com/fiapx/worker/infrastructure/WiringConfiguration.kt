package com.fiapx.worker.infrastructure

import com.fiapx.worker.application.ProcessVideoUseCase
import com.fiapx.worker.application.ProcessingMetrics
import com.fiapx.worker.application.ZipArchiver
import com.fiapx.worker.domain.EventPublisher
import com.fiapx.worker.domain.FrameExtractor
import com.fiapx.worker.domain.ObjectStorage
import com.fiapx.worker.infrastructure.ffmpeg.FfmpegFrameExtractor
import com.fiapx.worker.infrastructure.messaging.EventSerializer
import com.fiapx.worker.infrastructure.metrics.MicrometerProcessingMetrics
import com.fiapx.worker.infrastructure.messaging.RabbitEventPublisher
import com.fiapx.worker.infrastructure.messaging.VideoUploadedListener
import com.fiapx.worker.infrastructure.messaging.VideoUploadedParser
import com.fiapx.worker.infrastructure.storage.S3Clients
import com.fiapx.worker.infrastructure.storage.S3ObjectStorage
import com.fiapx.worker.infrastructure.storage.StorageProperties
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.amqp.rabbit.config.ContainerCustomizer
import org.springframework.amqp.rabbit.connection.ConnectionFactory
import org.springframework.amqp.rabbit.core.RabbitTemplate
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import software.amazon.awssdk.services.s3.S3Client
import tools.jackson.databind.json.JsonMapper
import java.time.Clock

/**
 * Liga cada porta do domínio ao seu adaptador e monta o caso de uso e o consumidor, tudo como `@Bean`, num só lugar.
 * Domínio, aplicação e adaptadores não têm anotação de componente do Spring.
 *
 * O serviço não declara exchanges, filas nem bindings: a topologia do RabbitMQ é da infraestrutura.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkerProperties::class, StorageProperties::class)
class WiringConfiguration {

	@Bean
	fun clock(): Clock = Clock.systemUTC()

	// destroyMethod padrão ("(inferred)") fecha o cliente S3 ao encerrar o contexto.
	@Bean
	fun s3Client(properties: StorageProperties): S3Client = S3Clients.create(properties)

	@Bean
	fun objectStorage(s3Client: S3Client, properties: StorageProperties): ObjectStorage = S3ObjectStorage(s3Client, properties.bucket)

	/** Limpa a pasta de trabalho na criação do bean, antes de qualquer consumo (o contêiner só inicia depois dos beans). */
	@Bean(initMethod = "clean")
	fun workDirCleaner(properties: WorkerProperties) = WorkDirCleaner(properties.workDirPath)

	/**
	 * Parar o contêiner (SIGTERM) espera os processamentos em andamento por [WorkerProperties.shutdownTimeout], em vez
	 * dos 5 s padrão do Spring AMQP: sem isso todo rollout ou redução de escala no meio de um vídeo abandona a mensagem e
	 * gasta uma das 3 entregas. O `spring.lifecycle.timeout-per-shutdown-phase` (application.properties) usa o mesmo valor.
	 */
	@Bean
	fun listenerContainerCustomizer(properties: WorkerProperties): ContainerCustomizer<SimpleMessageListenerContainer> =
		ContainerCustomizer { it.setShutdownTimeout(properties.shutdownTimeout.toMillis()) }

	@Bean
	fun frameExtractor(properties: WorkerProperties): FrameExtractor =
		FfmpegFrameExtractor(properties.ffmpeg.binary, properties.ffmpeg.timeout, properties.ffmpeg.threads)

	/**
	 * O template do worker é só dele (o do Boot recua quando já existe um). `mandatory` liga a devolução por falta de
	 * rota; a confirmação correlacionada vem da conexão (`spring.rabbitmq.publisher-confirm-type`). A devolução chega a
	 * quem publica pelo `CorrelationData`; o callback existe para o Spring AMQP não registrar "Returned message but no
	 * callback available" a cada mensagem sem rota (a falha já é registrada por quem publica).
	 */
	@Bean
	fun workerRabbitTemplate(connectionFactory: ConnectionFactory): RabbitTemplate = RabbitTemplate(connectionFactory).apply {
		setMandatory(true)
		setReturnsCallback { returned ->
			log.debug("publish.returned replyCode={} replyText={} routingKey={}", returned.replyCode, returned.replyText, returned.routingKey)
		}
	}

	@Bean
	fun eventSerializer(jsonMapper: JsonMapper) = EventSerializer(jsonMapper)

	@Bean
	fun eventPublisher(workerRabbitTemplate: RabbitTemplate, properties: WorkerProperties, serializer: EventSerializer): EventPublisher =
		RabbitEventPublisher(workerRabbitTemplate, properties.exchange, properties.confirmTimeout, serializer)

	@Bean
	fun zipArchiver() = ZipArchiver()

	@Bean
	fun processingMetrics(registry: MeterRegistry): ProcessingMetrics = MicrometerProcessingMetrics(registry)

	@Bean
	fun processVideoUseCase(
		storage: ObjectStorage,
		extractor: FrameExtractor,
		archiver: ZipArchiver,
		publisher: EventPublisher,
		clock: Clock,
		properties: WorkerProperties,
		metrics: ProcessingMetrics,
	) = ProcessVideoUseCase(
		storage, extractor, archiver, publisher, clock, properties.workDirPath, properties.storageRetryDelays, metrics = metrics,
	)

	@Bean
	fun videoUploadedParser(jsonMapper: JsonMapper) = VideoUploadedParser(jsonMapper)

	@Bean
	fun videoUploadedListener(parser: VideoUploadedParser, useCase: ProcessVideoUseCase) = VideoUploadedListener(parser, useCase)

	private companion object {
		val log = LoggerFactory.getLogger(WiringConfiguration::class.java)
	}
}
