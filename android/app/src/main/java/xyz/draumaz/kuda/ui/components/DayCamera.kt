package xyz.draumaz.kuda.ui.components

import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sinh
import kotlin.math.tan

internal class DayCamera(private var date: LocalDate) {
    private var pendingFlight = false
    private var animator: ValueAnimator? = null
    private var destination: CameraPosition? = null

    fun selectDate(next: LocalDate) {
        if (next != date) {
            pendingFlight = true
            date = next
        }
    }

    fun cancel() {
        pendingFlight = false
        animator?.cancel()
        animator = null
    }

    fun reset() {
        cancel()
        destination = null
    }

    fun focus(map: MapLibreMap, target: CameraPosition, viewport: Double, defaultDuration: Int) {
        if (target == destination) return
        val bounce = pendingFlight
        reset()
        destination = target
        val update = CameraUpdateFactory.newCameraPosition(target)
        if (!bounce) {
            map.animateCamera(update, defaultDuration)
            return
        }
        map.cancelTransitions()
        val initial = map.cameraPosition
        val origin = initial.target ?: return
        val dest = target.target ?: return
        val dx = (dest.longitude - origin.longitude) / 360.0
        val wrapped = dx - round(dx)
        val y = mercatorY(origin.latitude)
        val dy = mercatorY(dest.latitude) - y
        val flight = DayFlight(hypot(wrapped, dy), initial.zoom, target.zoom, viewport)
        if (!ValueAnimator.areAnimatorsEnabled() || flight.negligible) {
            map.moveCamera(update)
            return
        }
        animator = ValueAnimator.ofFloat(0f, 820f).apply {
            duration = 820
            interpolator = LinearInterpolator()
            addUpdateListener {
                val ms = (it.animatedValue as Float).toDouble()
                if (ms >= 820) {
                    map.moveCamera(update)
                } else {
                    val frame = flight.sample(ms)
                    val lat = Math.toDegrees(atan(sinh((y + dy * frame.progress) * 2 * PI)))
                    val lon = origin.longitude + wrapped * 360 * frame.progress
                    val position = CameraPosition.Builder(initial)
                        .target(LatLng(lat, lon).wrap()).zoom(frame.zoom).build()
                    map.moveCamera(CameraUpdateFactory.newCameraPosition(position))
                }
            }
            start()
        }
    }

    private fun mercatorY(latitude: Double) =
        asinh(tan(Math.toRadians(latitude.coerceIn(-85.051129, 85.051129)))) / (2 * PI)
}
