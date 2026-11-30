package com.fiapx.worker.infrastructure

import org.junit.jupiter.api.Test
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource
import java.nio.file.Path
import java.time.Duration
import kotlin.test.assertEquals

class WorkerPropertiesTest {

	private fun bind(vararg entries: Pair<String, String>): WorkerProperties =
		Binder(MapConfigurationPropertySource(mapOf(*entries))).bind("app.worker", WorkerProperties::class.java).orElseGet { WorkerProperties() }

	@Test
	fun `the defaults are the ones of the contract`() {
		val properties = WorkerProperties()

		assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)), properties.storageRetryDelays)
		assertEquals("fiapx.video", properties.exchange)
		assertEquals(Duration.ofSeconds(5), properties.confirmTimeout)
		assertEquals("ffmpeg", properties.ffmpeg.binary)
		assertEquals(Duration.ofMinutes(10), properties.ffmpeg.timeout)
		assertEquals(2, properties.ffmpeg.threads)
		assertEquals(Duration.ofSeconds(50), properties.shutdownTimeout)
	}

	@Test
	fun `every value can be set by property, as the ConfigMap does`() {
		val properties = bind(
			"app.worker.work-dir" to "/work",
			"app.worker.storage-retry-delays" to "1s,3s,9s",
			"app.worker.ffmpeg.binary" to "/usr/bin/ffmpeg",
			"app.worker.ffmpeg.timeout" to "30s",
			"app.worker.ffmpeg.threads" to "3",
			"app.worker.shutdown-timeout" to "45s",
		)

		assertEquals(3, properties.ffmpeg.threads)
		assertEquals(Duration.ofSeconds(45), properties.shutdownTimeout)
		assertEquals(Path.of("/work"), properties.workDir)
		assertEquals(listOf(Duration.ofSeconds(1), Duration.ofSeconds(3), Duration.ofSeconds(9)), properties.storageRetryDelays)
		assertEquals("/usr/bin/ffmpeg", properties.ffmpeg.binary)
		assertEquals(Duration.ofSeconds(30), properties.ffmpeg.timeout)
	}

	@Test
	fun `a partial nested setting keeps the other default`() {
		val properties = bind("app.worker.ffmpeg.timeout" to "30s")

		assertEquals("ffmpeg", properties.ffmpeg.binary)
		assertEquals(Duration.ofSeconds(30), properties.ffmpeg.timeout)
	}
}
