@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.components

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/**
 * Kinetic M3 Expressive popup dialog inspired by Nickel's ScallopFrame lift/fade and
 * Sustenance's frosted Glass surfaces. Stays mounted while animating out so both enter
 * (expressive spring scale + rise + fade) and exit (fast smooth fade + sink) complete cleanly.
 */
@Composable
fun KineticModal(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    val pbState = remember { PredictiveBackState() }
    var restoreBack by remember { mutableStateOf<Job?>(null) }
    var mounted by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val enterSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()

    LaunchedEffect(visible) {
        if (visible) {
            restoreBack?.cancel()
            pbState.isSwipeActive = false
            pbState.progress = 0f
            pbState.edge = null
            closing = false
            mounted = true
            progress.animateTo(1f, enterSpec)
        } else if (mounted && !closing) {
            closing = true
            progress.animateTo(0f, tween(170, easing = FastOutSlowInEasing))
            mounted = false
            closing = false
        }
    }

    fun dismissAnimated() {
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(0f, tween(170, easing = FastOutSlowInEasing))
            mounted = false
            closing = false
            onDismiss()
        }
    }

    if (!mounted && !visible) return

    val modalShape = RoundedCornerShape(32.dp)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh

    Dialog(
        onDismissRequest = ::dismissAnimated,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = false,
        ),
    ) {
        PredictiveBackHandler(enabled = mounted && !closing) { backProgress ->
            restoreBack?.cancel()
            pbState.isSwipeActive = true
            try {
                backProgress.collect { event ->
                    pbState.edge = event.swipeEdge
                    pbState.progress = event.progress
                }
                pbState.isSwipeActive = false
                pbState.progress = 0f
                pbState.edge = null
                mounted = false
                closing = false
                onDismiss()
            } catch (cancelled: CancellationException) {
                restoreBack = scope.launch {
                    animate(pbState.progress, 0f, animationSpec = tween(120)) { value, _ ->
                        pbState.progress = value
                    }
                    pbState.isSwipeActive = false
                    pbState.edge = null
                }
                throw cancelled
            }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Color.Black.copy(
                        alpha = 0.52f * progress.value.coerceIn(0f, 1f) * (1f - pbState.progress).coerceIn(0f, 1f)
                    )
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = ::dismissAnimated,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .fillMaxWidth()
                    .widthIn(max = 420.dp)
                    .graphicsLayer {
                        val p = progress.value
                        alpha = p.coerceIn(0f, 1f)
                        scaleX = 0.90f + 0.10f * p
                        scaleY = 0.90f + 0.10f * p
                        translationY = (1f - p) * 26.dp.toPx()
                    }
                    .overlayBack(pbState)
                    .then(
                        if (GlassSupported) {
                            Modifier.glass(modalShape, surfaceColor.copy(alpha = 0.86f))
                        } else {
                            Modifier.shadow(
                                24.dp,
                                modalShape,
                                ambientColor = Color.Black.copy(alpha = 0.35f),
                                spotColor = Color.Black.copy(alpha = 0.35f),
                            )
                        }
                    )
                    // Absorb card taps so they don't dismiss via the scrim click handler.
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
                shape = modalShape,
                color = glassOr(surfaceColor),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(22.dp),
                    content = { content(::dismissAnimated) },
                )
            }
        }
    }
}
