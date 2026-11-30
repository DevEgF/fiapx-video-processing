package com.fiapx.video.application

import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.PublishFailedException
import com.fiapx.video.support.LogCapture
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OutboxRelayTest {

	private val store = FakeStore()
	private val publisher = ScriptedPublisher()
	private val relay = OutboxRelay(store, publisher)

	private fun entry(key: String = "video.uploaded") = OutboxEntry(UUID.randomUUID(), key, "{}", Instant.now())

	@Test
	fun `publishes the pending rows in order and reports how many it published`() {
		val rows = listOf(entry(), entry(), entry()).also { store.pending += it }

		assertEquals(3, relay.publishPending())

		assertEquals(rows, publisher.published)
		assertTrue(store.pending.isEmpty())
	}

	@Test
	fun `passes the batch size to the store`() {
		repeat(5) { store.pending += entry() }

		assertEquals(2, relay.publishPending(2))
		assertEquals(3, store.pending.size)
	}

	@Test
	fun `a failure keeps the row pending, stops the batch and does not throw`() {
		val rows = listOf(entry(), entry(), entry()).also { store.pending += it }
		publisher.failOn = rows[1].id

		val published = LogCapture.capturing(OutboxRelay::class.java.name) { logs ->
			val count = relay.publishPending()
			val warning = logs.events.single()
			assertEquals("WARN", warning.level.toString())
			assertTrue(warning.formattedMessage.contains(rows[1].id.toString()))
			count
		}

		assertEquals(1, published)
		assertEquals(rows.drop(1), store.pending)
	}

	@Test
	fun `any exception from the publisher is a failure of that row, never propagated to the scheduler`() {
		store.pending += entry()
		publisher.unexpected = IllegalStateException("conexão caiu no meio")

		val published = LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() }

		assertEquals(0, published)
		assertEquals(1, store.pending.size)
	}

	@Test
	fun `with nothing pending it publishes nothing`() {
		assertEquals(0, relay.publishPending())
	}

	private class FakeStore : OutboxStore {
		val pending = mutableListOf<OutboxEntry>()

		override fun relayPending(batchSize: Int, relay: (OutboxEntry) -> Boolean): Int {
			var count = 0
			for (entry in pending.take(batchSize)) {
				if (!relay(entry)) break
				pending.remove(entry)
				count++
			}
			return count
		}
	}

	private class ScriptedPublisher : OutboxPublisher {
		val published = mutableListOf<OutboxEntry>()
		var failOn: UUID? = null
		var unexpected: RuntimeException? = null

		override fun publish(entry: OutboxEntry) {
			unexpected?.let { throw it }
			if (entry.id == failOn) throw PublishFailedException("broker recusou")
			published += entry
		}
	}
}
