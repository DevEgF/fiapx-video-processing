package com.fiapx.video.application

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UploadAdmissionTest {

	@Test
	fun `reserves while it fits and refuses without reserving when it does not`() {
		val admission = UploadAdmission(100)

		assertTrue(admission.tryReserve(60))
		assertFalse(admission.tryReserve(41))
		assertEquals(60, admission.inFlightBytes)
		assertTrue(admission.tryReserve(40))
		assertEquals(100, admission.inFlightBytes)
		assertFalse(admission.tryReserve(1))
	}

	@Test
	fun `release gives the budget back, and releasing more than reserved leaves zero, never negative`() {
		val admission = UploadAdmission(100)
		admission.tryReserve(70)

		admission.release(30)
		assertEquals(40, admission.inFlightBytes)
		admission.release(500)
		assertEquals(0, admission.inFlightBytes)
		assertTrue(admission.tryReserve(100))
	}

	@Test
	fun `negative sizes are programming errors`() {
		val admission = UploadAdmission(100)

		assertThrows<IllegalArgumentException> { admission.tryReserve(-1) }
		assertThrows<IllegalArgumentException> { admission.release(-1) }
	}

	@Test
	fun `concurrent reservations never exceed the budget`() {
		val admission = UploadAdmission(1_000)
		val threads = 32
		val executor = Executors.newFixedThreadPool(threads)
		val start = CountDownLatch(1)
		val accepted = AtomicInteger()
		val peakExceeded = AtomicInteger()
		try {
			val futures = (1..threads).map {
				executor.submit {
					start.await()
					repeat(50) {
						if (admission.tryReserve(10)) {
							accepted.incrementAndGet()
							if (admission.inFlightBytes > 1_000) peakExceeded.incrementAndGet()
						}
					}
				}
			}
			start.countDown()
			futures.forEach { it.get(30, TimeUnit.SECONDS) }
		} finally {
			executor.shutdownNow()
		}

		assertEquals(100, accepted.get(), "só cabem 100 reservas de 10 em 1000")
		assertEquals(0, peakExceeded.get())
		assertEquals(1_000, admission.inFlightBytes)
	}

	@Test
	fun `a failed request that releases its reservation frees the budget for the next one`() {
		val admission = UploadAdmission(100)
		admission.tryReserve(100)
		assertFalse(admission.tryReserve(1))

		try {
			error("requisição falhou no meio")
		} catch (_: IllegalStateException) {
			admission.release(100)
		}

		assertEquals(0, admission.inFlightBytes)
		assertTrue(admission.tryReserve(100))
	}
}
