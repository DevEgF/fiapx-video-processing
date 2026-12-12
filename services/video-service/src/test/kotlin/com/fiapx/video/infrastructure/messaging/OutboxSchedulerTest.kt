package com.fiapx.video.infrastructure.messaging

import ch.qos.logback.classic.Level
import com.fiapx.video.application.OutboxRelay
import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.RelayOutcome
import com.fiapx.video.support.LogCapture
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OutboxSchedulerTest {

	private var failure: RuntimeException? = null
	private val rounds = mutableListOf<Int>()
	private val store = object : OutboxStore {
		override fun relayPending(batchSize: Int, relay: (OutboxEntry) -> RelayOutcome): Int {
			rounds += batchSize
			failure?.let { throw it }
			relay(OutboxEntry(UUID.randomUUID(), "video.uploaded", "{}", Instant.now()))
			return 1
		}
	}
	private val scheduler = OutboxScheduler(OutboxRelay(store, object : OutboxPublisher { override fun publish(entry: OutboxEntry) {} }), 7)

	@Test
	fun `a round runs the relay with the configured batch size`() {
		scheduler.poll()

		assertEquals(listOf(7), rounds)
	}

	@Test
	fun `an exception from the relay does not escape, is logged with its stack, and the next round still runs`() {
		failure = IllegalStateException("banco fora do ar")

		val events = LogCapture.capturing(OutboxScheduler::class.java.name) { logs ->
			scheduler.poll()
			logs.events
		}

		val event = events.single()
		assertEquals(Level.WARN, event.level)
		assertEquals(IllegalStateException::class.java.name, assertNotNull(event.throwableProxy).className)
		failure = null
		scheduler.poll()
		assertEquals(2, rounds.size)
		assertTrue(rounds.all { it == 7 })
	}
}
