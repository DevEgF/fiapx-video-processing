package com.fiapx.video.support

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.utility.DockerImageName
import java.time.Duration

/**
 * O mesmo servidor S3 do cluster (SeaweedFS 4.55, modo `server -s3`), com credenciais geradas na hora.
 * O HTTP anônimo devolve 403, por isso a espera é só pela porta; o bucket é criado pelo teste, com
 * repetição, porque o filer demora alguns segundos a mais que a porta.
 */
class SeaweedFsContainer : GenericContainer<SeaweedFsContainer>(DockerImageName.parse("chrislusf/seaweedfs:4.55")) {

	val accessKey: String = TestData.randomToken()
	val secretKey: String = TestData.randomToken(32)

	init {
		withCommand("server", "-dir=/data", "-s3", "-s3.port=8333", "-ip.bind=0.0.0.0", "-master.volumeSizeLimitMB=256")
		withEnv("AWS_ACCESS_KEY_ID", accessKey)
		withEnv("AWS_SECRET_ACCESS_KEY", secretKey)
		withExposedPorts(S3_PORT)
		waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(90)))
	}

	val endpoint: String
		get() = "http://$host:${getMappedPort(S3_PORT)}"

	private companion object {
		const val S3_PORT = 8333
	}
}
