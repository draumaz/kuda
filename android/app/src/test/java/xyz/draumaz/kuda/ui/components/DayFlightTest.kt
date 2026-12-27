package xyz.draumaz.kuda.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

class DayFlightTest {
    @Test fun landsExactlyAndMovesContinuously() {
        assertTrue(DayFlight(0.0, 12.0, 12.0, 480.0).negligible)
        for (distance in listOf(0.0, 0.00001, 0.001, 0.45)) {
            val flight = DayFlight(distance, 16.0, 12.0, 480.0)
            assertEquals(0.0, flight.sample(0.0).progress, 1e-9)
            assertEquals(1.0, flight.sample(820.0).progress, 1e-9)
            assertEquals(16.0, flight.sample(0.0).zoom, 1e-9)
            assertEquals(12.0, flight.sample(820.0).zoom, 1e-9)
            for (ms in 1..820) {
                val frame = flight.sample(ms.toDouble())
                val prev = flight.sample(ms - 1.0)
                assertTrue(abs(frame.zoom - prev.zoom) < 0.15)
                assertTrue(abs(frame.progress - prev.progress) < 0.06)
            }
        }
    }

    @Test fun boundsBounceInScreenPixels() {
        for (distance in listOf(0.00001, 0.0003, 0.45)) {
            val flight = DayFlight(distance, 14.0, 14.0, 480.0)
            assertTrue(flight.sample(80.0).progress < 0)
            assertTrue(flight.sample(690.0).progress > 1)
            for (ms in 0..820) {
                val frame = flight.sample(ms.toDouble())
                val px = distance * 512 * 2.0.pow(frame.zoom)
                assertTrue(frame.progress * px >= -6.00001)
                assertTrue((frame.progress - 1) * px <= 9.00001)
            }
        }
    }
}
