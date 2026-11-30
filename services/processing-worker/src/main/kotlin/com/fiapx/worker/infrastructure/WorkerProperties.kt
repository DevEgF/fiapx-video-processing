package com.fiapx.worker.infrastructure

import org.springframework.boot.context.properties.ConfigurationProperties
import java.nio.file.Path
import java.time.Duration

/**
 * Propriedades `app.worker.*`. A fila e a concorrência (`app.worker.queue`, `app.worker.concurrency`) são lidas só pelo
 * `@RabbitListener`, por placeholder, e têm o valor em `application.properties`; não repetem aqui.
 */
@ConfigurationProperties("app.worker")
data class WorkerProperties(
	/** Pasta onde cada processamento cria a sua; no cluster, um emptyDir. */
	val workDir: Path = Path.of(System.getProperty("java.io.tmpdir"), "worker"),
	/** Esperas entre as tentativas locais de download e de envio do zip (uma tentativa a mais que as esperas). */
	val storageRetryDelays: List<Duration> = listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)),
	val exchange: String = "fiapx.video",
	val confirmTimeout: Duration = Duration.ofSeconds(5),
	/**
	 * Quanto o contêiner de escuta espera, ao parar (SIGTERM), os processamentos em andamento terminarem. Passado esse
	 * tempo a mensagem fica sem confirmação e volta à fila, gastando uma das 3 entregas. Precisa ser MENOR que o
	 * `terminationGracePeriodSeconds` do Deployment (60 s), senão o kubelet mata o pod antes do fim da espera.
	 */
	val shutdownTimeout: Duration = Duration.ofSeconds(50),
	val ffmpeg: Ffmpeg = Ffmpeg(),
) {
	init {
		requireSafeWorkDir(workDir)
	}

	companion object {
		/**
		 * A pasta é esvaziada na partida; um valor em branco (vira o diretório atual), relativo ou uma raiz apagaria o que
		 * não é do worker. Validado aqui, uma vez, ao ligar a propriedade: a aplicação nem sobe.
		 */
		fun requireSafeWorkDir(workDir: Path) {
			val normalized = workDir.normalize()
			require(normalized.isAbsolute && normalized.root != normalized && normalized.nameCount >= 1) {
				"Valor inseguro para app.worker.work-dir: '$workDir'. Informe um caminho absoluto que não seja a raiz do sistema de arquivos (por exemplo, /work)."
			}
		}
	}

	data class Ffmpeg(
		val binary: String = "ffmpeg",
		val timeout: Duration = Duration.ofMinutes(10),
		/** Threads de decodificação do ffmpeg; o padrão é o limite de CPU do pod. */
		val threads: Int = 2,
	)
}
