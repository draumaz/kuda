package xyz.draumaz.kuda.ui.components

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.PathParser
import androidx.core.view.doOnLayout
import xyz.draumaz.kuda.R
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

// Cover the first app frame before Android releases the starting window. Installing
// the mask in an exit listener instead can expose the app for a frame on cold starts.
internal fun ViewGroup.revealThroughLogo() {
    if (!ValueAnimator.areAnimatorsEnabled()) return
    doOnLayout {
        val mask = LogoReveal(context)
        mask.layout(0, 0, width, height)
        overlay.add(mask)
        mask.onFinished = { overlay.remove(mask) }
    }
}

private class LogoReveal(context: Context) : View(context) {
    // Theme.SplashScreen uses a 288dp canvas for icons without a background.
    private val initialScale = 288f * resources.displayMetrics.density / 108f
    private val duration = 650f * Settings.Global.getFloat(
        context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f,
    )
    private var lastFrame = 0L
    private var elapsed = 0L
    lateinit var onFinished: () -> Unit
    private val backgroundColor = context.getColor(R.color.splash_background)
    private val arrivalColor = context.getColor(R.color.logo_arrival)
    private val departureColor = context.getColor(R.color.logo_departure)
    private val route = PathParser.createPathFromPathData(context.getString(R.string.logo_route))
    private val arrival = PathParser.createPathFromPathData(context.getString(R.string.logo_arrival))
    private val departure = PathParser.createPathFromPathData(context.getString(R.string.logo_departure))
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        blendMode = BlendMode.SRC
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        // Count rendered frames so slow map initialization cannot skip the entire flight.
        val now = drawingTime
        if (lastFrame != 0L) elapsed += (now - lastFrame).coerceIn(0L, 40L)
        lastFrame = now
        if (elapsed >= duration || !ValueAnimator.areAnimatorsEnabled()) {
            post { onFinished() }
            return
        }
        postInvalidateOnAnimation()
        val progress = elapsed / duration
        val pull = smooth(progress / .21f)
        val launch = ((progress - .21f) / .79f).coerceIn(0f, 1f)
        // Release from rest at maximum compression, then damp the rebound as we fly through.
        val spring = exp(-5f * launch) * (cos(18f * launch) + 5f / 18f * sin(18f * launch))
        val compression = pull * spring
        val stretch = 1f + .055f * compression
        val end = hypot(width.toFloat(), height.toFloat()) / 9f
        val scale = initialScale * (1f - .24f * compression) * (end / initialScale).pow(launch * launch)
        val opacity = (255 * (1 - smooth((launch - .25f) / .37f))).toInt()
        val veil = (255 * (1 - smooth((launch - .68f) / .32f))).toInt()

        // SRC replaces the splash pixels with translucent ink, revealing live content below.
        val layer = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), veil)
        canvas.drawColor(backgroundColor)
        canvas.translate(width / 2f, height / 2f)
        canvas.scale(scale * stretch, scale / stretch)
        // Keep the vector's center fixed. Close the gap between the arms as the ink clears.
        canvas.translate(-54f, -54f)
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 9f + 10f * smooth((launch - .45f) / .32f)
        ink.color = Color.WHITE
        ink.alpha = opacity
        canvas.drawPath(route, ink)
        ink.style = Paint.Style.FILL
        ink.color = arrivalColor
        ink.alpha = opacity
        canvas.drawPath(arrival, ink)
        ink.color = departureColor
        ink.alpha = opacity
        canvas.drawPath(departure, ink)
        canvas.restoreToCount(layer)
    }

    private fun smooth(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3 - 2 * x)
    }
}
