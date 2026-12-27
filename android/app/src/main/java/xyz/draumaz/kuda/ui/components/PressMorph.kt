package xyz.draumaz.kuda.ui.components

import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val PRESSED_SCALE = 0.88f
const val MIN_PRESS_SHOWN_MS = 160L

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Modifier.pressScale(interactionSource: InteractionSource, pressedScale: Float = PRESSED_SCALE): Modifier {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun pressMorphCorner(interaction: InteractionSource, rest: Dp, pressed: Dp = rest * 0.5f): Dp {
    val corner by animateDpAsState(
        if (pressShown(interaction)) pressed else rest,
        MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "pressMorph",
    )
    return corner
}

@Composable
fun pressShown(interaction: InteractionSource): Boolean {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(interaction) {
        coroutineScope {
            var pressedAt = 0L
            var letGo: Job? = null
            interaction.interactions.collect { i ->
                when (i) {
                    is PressInteraction.Press -> {
                        letGo?.cancel()
                        pressedAt = SystemClock.uptimeMillis()
                        shown = true
                    }
                    is PressInteraction.Release -> {
                        letGo?.cancel()
                        val hold = (MIN_PRESS_SHOWN_MS - (SystemClock.uptimeMillis() - pressedAt)).coerceIn(0, MIN_PRESS_SHOWN_MS)
                        letGo = launch {
                            delay(hold)
                            shown = false
                        }
                    }
                    is PressInteraction.Cancel -> {
                        letGo?.cancel()
                        shown = false
                    }
                }
            }
        }
    }
    return shown
}

@Composable
fun Modifier.groupRowClip(first: Boolean, last: Boolean, outer: Dp = 24.dp, inner: Dp = 4.dp): Modifier {
    val press = remember { MutableInteractionSource() }
    val c = pressMorphCorner(press, rest = inner, pressed = outer)
    val top = if (first) outer else c
    val bottom = if (last) outer else c
    return watchPress(press).clip(RoundedCornerShape(top, top, bottom, bottom))
}

fun Modifier.watchPress(interaction: MutableInteractionSource): Modifier = pointerInput(interaction) {
    suspend fun AwaitPointerEventScope.end(id: PointerId): Boolean {
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == id } ?: return false
            if (!c.pressed) return true
            if (c.isConsumed && !c.changedToDownIgnoreConsumed()) return false
        }
    }
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val early = withTimeoutOrNull(100L) { end(down.id) }
        if (early == false) return@awaitEachGesture
        val press = PressInteraction.Press(down.position)
        interaction.tryEmit(press)
        val lifted = early ?: end(down.id)
        interaction.tryEmit(if (lifted) PressInteraction.Release(press) else PressInteraction.Cancel(press))
    }
}
