package xyz.draumaz.kuda.ui.components

import androidx.activity.BackEventCompat
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.navigation.NavBackStackEntry

private const val TAB_MILLIS = 190
private const val TAB_FADE_MILLIS = 115

val kudaTabEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    fadeIn(tween(TAB_FADE_MILLIS, delayMillis = TAB_MILLIS - TAB_FADE_MILLIS, easing = LinearEasing)) +
        slideInHorizontally(tween(TAB_MILLIS, easing = LinearEasing)) { it / 28 }
}

val kudaTabExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(tween(TAB_FADE_MILLIS, easing = LinearEasing))
}

@Stable
class PredictiveBackState {
    var edge by mutableStateOf<Int?>(null)
    var progress by mutableFloatStateOf(0f)
    var isSwipeActive by mutableStateOf(false)
}

// Navigation seeks through these linear specs with the finger. Use the same timing for
// ordinary pops so finishing a swipe never switches to a different motion (Sustenance soft wipe).
private const val BACK_MILLIS = 200
private const val FADE_MILLIS = 120

fun backEnter(): EnterTransition = fadeIn(
    tween(FADE_MILLIS, delayMillis = BACK_MILLIS - FADE_MILLIS, easing = LinearEasing)
)

private fun backDirection(edge: Int?) = when (edge) {
    BackEventCompat.EDGE_LEFT -> 1
    BackEventCompat.EDGE_RIGHT -> -1
    else -> 0
}

fun backExit(edge: Int? = null): ExitTransition {
    val fade = fadeOut(tween<Float>(FADE_MILLIS, easing = LinearEasing))
    val sign = backDirection(edge)
    if (sign == 0) return fade
    return fade + slideOutHorizontally(tween(BACK_MILLIS, easing = LinearEasing)) {
        sign * it / 16
    }
}

// Modals sit outside the NavHost. Seek the same fade and travel directly.
fun Modifier.overlayBack(state: PredictiveBackState): Modifier = graphicsLayer {
    alpha = (1f - state.progress * BACK_MILLIS / FADE_MILLIS).coerceIn(0f, 1f)
    translationX = backDirection(state.edge) * size.width * state.progress / 16f
}
