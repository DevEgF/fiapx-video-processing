package com.fiapx.worker.support

import com.fiapx.worker.infrastructure.storage.S3Clients
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.context.annotation.Import
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import software.amazon.awssdk.services.s3.S3Client
import java.nio.file.Files
import java.nio.file.Path

/**
 * Base dos testes de integração: a aplicação inteira contra o RabbitMQ (com a topologia canônica) e o servidor S3
 * reais, com o ffmpeg real. Os contêineres vêm de [TestInfrastructure] e sobem uma vez por JVM; todas as classes que
 * herdam daqui compartilham um único contexto do Spring. As esperas entre tentativas locais de armazenamento são
 * zero, para um teste de falha repetível não levar 6 s por entrega.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(WorkerHooksConfiguration::class)
abstract class IntegrationTest {

	companion object {
		val workDir: Path = Files.createTempDirectory("worker-trabalho")

		/** Pasta deixada por uma execução "morta", criada antes do contexto: a subida do worker tem de apagá-la. */
		val staleFolder: Path = Files.createDirectories(workDir.resolve("abandonada-1/frames")).also {
			Files.writeString(it.resolve("frame_0001.png"), "resto")
		}

		/** Cliente S3 do teste, com o bucket criado. */
		val s3: S3Client by lazy {
			S3Clients.create(TestInfrastructure.storageProperties()).also { TestInfrastructure.ensureBucket(it) }
		}

		@JvmStatic
		@DynamicPropertySource
		fun properties(registry: DynamicPropertyRegistry) {
			val rabbit = TestInfrastructure.rabbit
			registry.add("spring.rabbitmq.host") { rabbit.host }
			registry.add("spring.rabbitmq.port") { rabbit.amqpPort }
			registry.add("spring.rabbitmq.username") { rabbit.adminUsername }
			registry.add("spring.rabbitmq.password") { rabbit.adminPassword }
			val storage = TestInfrastructure.storage
			registry.add("app.storage.endpoint") { storage.endpoint }
			registry.add("app.storage.access-key") { storage.keyId }
			registry.add("app.storage.secret-key") { storage.keyValue }
			registry.add("app.worker.work-dir") { workDir.toString() }
			registry.add("app.worker.storage-retry-delays") { "0s,0s" }
			registry.add("management.health.rabbit.enabled") { "false" }
		}
	}
}
