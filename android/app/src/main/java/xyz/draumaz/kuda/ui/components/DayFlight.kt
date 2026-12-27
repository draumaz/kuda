package xyz.draumaz.kuda.ui.components

import kotlin.math.abs
import kotlin.math.acosh
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sinh

// Distances are fractions of a Mercator world. Match web's dayFlight.ts.
internal class DayFlight(
    private val distance: Double,
    from: Double,
    to: Double,
    private val viewport: Double,
) {
    private val start = viewport / (512 * 2.0.pow(from))
    private val end = viewport / (512 * 2.0.pow(to))
    private val travel = distance * viewport / max(start, end)
    private val strength = smooth(max(travel / 160, abs(to - from)))
    val negligible = travel < 1 && abs(to - from) < 0.005

    // Interpolate center and visible width along a hyperbolic arc for distant days.
    private val length = acosh(max(1.0, (start * start + end * end + 4 * distance * distance) / (2 * start * end)))
    private fun weight(t: Double) = if (length < 1e-6) t else sinh(t * length) / sinh(length)

    private fun smooth(t: Double): Double {
        val u = t.coerceIn(0.0, 1.0)
        return u * u * (3 - 2 * u)
    }

    data class Frame(val progress: Double, val zoom: Double)

    fun sample(ms: Double): Frame {
        val p = smooth((ms - 80) / 540)
        val a = weight(1 - p) / start
        val b = weight(p) / end
        val pull = smooth(ms / 110) - smooth((ms - 110) / 150)
        val settle = smooth((ms - 535) / 155) - smooth((ms - 690) / 130)
        val zoom = log2(viewport * (a + b) / 512) + strength * (0.045 * settle - 0.07 * pull)
        val offset = (9 * settle - 6 * pull) * smooth(travel / 160)
        val delta = if (distance == 0.0) 0.0 else offset / (distance * 512 * 2.0.pow(zoom))
        return Frame(b / (a + b) + delta, zoom)
    }
}
