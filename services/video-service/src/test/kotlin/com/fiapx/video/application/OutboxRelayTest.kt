package com.fiapx.video.application

import com.fiapx.video.domain.OutboxEntry
import com.fiapx.video.domain.OutboxPublisher
import com.fiapx.video.domain.OutboxStore
import com.fiapx.video.domain.PublishFailedException
import com.fiapx.video.domain.RelayOutcome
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
	fun `a failure of the whole broker keeps the row pending, stops the batch and does not throw`() {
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
	fun `a row the broker refuses stays pending with a warning that names it and its key, and the batch goes on`() {
		val rows = listOf(entry("video.uploaded"), entry("video.sem.rota"), entry("video.processing.failed")).also { store.pending += it }
		publisher.rowFailureOn = rows[1].id

		val (published, events) = LogCapture.capturing(OutboxRelay::class.java.name) { logs -> relay.publishPending() to logs.events }

		assertEquals(2, published)
		assertEquals(listOf(rows[0], rows[2]), publisher.published)
		assertEquals(listOf(rows[1]), store.pending)
		val warning = events.single()
		assertEquals("WARN", warning.level.toString())
		assertTrue(warning.formattedMessage.contains(rows[1].id.toString()))
		assertTrue(warning.formattedMessage.contains("video.sem.rota"))
	}

	@Test
	fun `several unpublishable rows in a row never block the ones behind them`() {
		val rows = (1..4).map { entry() }.also { store.pending += it }
		publisher.rowFailureOn = rows[0].id
		publisher.rowFailureAlso = rows[1].id

		val published = LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() }

		assertEquals(2, published)
		assertEquals(rows.drop(2), publisher.published)
		assertEquals(rows.take(2), store.pending)
	}

	@Test
	fun `a broker wide failure after a skipped row still stops the batch`() {
		val rows = (1..3).map { entry() }.also { store.pending += it }
		publisher.rowFailureOn = rows[0].id
		publisher.failOn = rows[1].id

		val published = LogCapture.capturing(OutboxRelay::class.java.name) { relay.publishPending() }

		assertEquals(0, published)
		assertEquals(rows, store.pending)
	}

	@Test
	fun `any exception from the publisher is a failure of the broker, never propagated to the scheduler`() {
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

		override fun relayPending(batchSize: Int, relay: (OutboxEntry) -> RelayOutcome): Int {
			var count = 0
			for (entry in pending.take(batchSize)) {
				when (relay(entry)) {
					RelayOutcome.PUBLISHED -> {
						pending.remove(entry)
						count++
					}
					RelayOutcome.SKIPPED -> Unit
					RelayOutcome.STOP -> return count
				}
			}
			return count
		}
	}

	private class ScriptedPublisher : OutboxPublisher {
		val published = mutableListOf<OutboxEntry>()
		var failOn: UUID? = null
		var rowFailureOn: UUID? = null
		var rowFailureAlso: UUID? = null
		var unexpected: RuntimeException? = null

		override fun publish(entry: OutboxEntry) {
			unexpected?.let { throw it }
			if (entry.id == failOn) throw PublishFailedException("broker fora")
			if (entry.id == rowFailureOn || entry.id == rowFailureAlso) throw PublishFailedException("sem rota", rowSpecific = true)
			published += entry
		}
	}
}
