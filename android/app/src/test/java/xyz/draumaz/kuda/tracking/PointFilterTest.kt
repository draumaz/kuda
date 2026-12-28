package xyz.draumaz.kuda.tracking

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointFilterTest {

    @Test
    fun rejectsCoarseAccuracyAndAcceptsCrispFix() {
        val prev = CandidateFix(1_000_000L, 37.7749, -122.4194, 12f, 1.0f)
        val bad = CandidateFix(1_060_000L, 37.7755, -122.4185, 180f, 1.0f)
        val good = CandidateFix(1_060_000L, 37.7755, -122.4185, 15f, 1.5f)
        assertFalse(PointFilter.shouldAccept(bad, prev))
        assertTrue(PointFilter.shouldAccept(good, prev))
    }

    @Test
    fun rejectsTeleportSpike() {
        val prev = CandidateFix(1_000_000L, 37.7749, -122.4194, 10f, 0f)
        // ~11 km in 10 seconds = 1100 m/s
        val spike = CandidateFix(1_010_000L, 37.8749, -122.4194, 10f, 0f)
        assertFalse(PointFilter.shouldAccept(spike, prev))
    }

    @Test
    fun rejectsStationaryJitter() {
        val prev = CandidateFix(1_000_000L, 37.77490, -122.41940, 10f, 0f)
        val jitter = CandidateFix(1_030_000L, 37.77492, -122.41941, 10f, 0f)
        assertFalse(PointFilter.shouldAccept(jitter, prev))
    }

    @Test
    fun distanceThresholdStillLetsThroughEvidenceOfAStop() {
        val prev = CandidateFix(1_000_000L, 1.0, 2.0, 8f, 0f)
        val drift = prev.copy(recordedAtMs = 1_060_000L, lat = 1.00012)
        assertFalse(PointFilter.shouldAccept(drift, prev, 20f))
        assertTrue(PointFilter.shouldAccept(drift, prev, 10f))
        assertTrue(PointFilter.shouldAccept(prev.copy(recordedAtMs = 1_120_000L), prev, 75f))
    }
}
