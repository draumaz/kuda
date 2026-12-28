package xyz.draumaz.kuda.tracking

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class CandidateFix(
    val recordedAtMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float?,
    val speedMps: Float?,
)

/**
 * Lightweight pre-queue filter so noisy cell-tower jumps, impossible teleports, and
 * stationary jitter never bloat SQLite or waste upload radio wakes.
 */
object PointFilter {
    private const val EARTH_RADIUS_M = 6_371_000.0
    private const val MAX_ACCURACY_NORMAL_M = 100f
    private const val MAX_ACCURACY_AFTER_GAP_M = 250f
    private const val LONG_GAP_MS = 10 * 60_000L
    private const val MAX_SPEED_MPS = 350.0
    private const val JITTER_DIST_M = 10.0
    private const val JITTER_WINDOW_MS = 120_000L

    fun shouldAccept(candidate: CandidateFix, lastAccepted: CandidateFix?, minDistanceM: Float = 0f): Boolean {
        if (candidate.lat.isNaN() || candidate.lon.isNaN()) return false
        if (candidate.lat !in -90.0..90.0 || candidate.lon !in -180.0..180.0) return false
        if (candidate.recordedAtMs <= 0L) return false

        val dtMs = if (lastAccepted != null) candidate.recordedAtMs - lastAccepted.recordedAtMs else Long.MAX_VALUE
        if (lastAccepted != null && dtMs <= 0L) return false

        val acc = candidate.accuracyM
        if (acc != null) {
            val maxAcc = if (dtMs > LONG_GAP_MS) MAX_ACCURACY_AFTER_GAP_M else MAX_ACCURACY_NORMAL_M
            if (acc > maxAcc) return false
        }

        if (lastAccepted != null) {
            val dist = haversineMeters(lastAccepted.lat, lastAccepted.lon, candidate.lat, candidate.lon)
            val dtSec = dtMs / 1000.0
            if (dtSec > 0 && dist / dtSec > MAX_SPEED_MPS && dist < 100_000.0) {
                return false
            }
            // A provider distance gate can suppress all evidence of a stop.
            // Keep the preset spacing for moving points but allow a stationary sample every two minutes.
            if (dist < maxOf(JITTER_DIST_M, minDistanceM.toDouble()) && dtMs < JITTER_WINDOW_MS) {
                return false
            }
        }
        return true
    }

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dPhi = Math.toRadians(lat2 - lat1)
        val dLam = Math.toRadians(lon2 - lon1)
        val a = sin(dPhi / 2) * sin(dPhi / 2) +
            cos(phi1) * cos(phi2) * sin(dLam / 2) * sin(dLam / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }
}
