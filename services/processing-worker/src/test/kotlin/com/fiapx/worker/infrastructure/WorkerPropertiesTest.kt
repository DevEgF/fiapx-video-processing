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

		assertEquals("video.process", properties.queue)
		assertEquals(2, properties.concurrency)
		assertEquals(listOf(Duration.ofSeconds(2), Duration.ofSeconds(4)), properties.storageRetryDelays)
		assertEquals("fiapx.video", properties.exchange)
		assertEquals(Duration.ofSeconds(5), properties.confirmTimeout)
		assertEquals("ffmpeg", properties.ffmpeg.binary)
		assertEquals(Duration.ofMinutes(10), properties.ffmpeg.timeout)
	}

	@Test
	fun `every value can be set by property, as the ConfigMap does`() {
		val properties = bind(
			"app.worker.concurrency" to "4",
			"app.worker.work-dir" to "/work",
			"app.worker.storage-retry-delays" to "1s,3s,9s",
			"app.worker.ffmpeg.binary" to "/usr/bin/ffmpeg",
			"app.worker.ffmpeg.timeout" to "30s",
		)

		assertEquals(4, properties.concurrency)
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
