@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package xyz.draumaz.kuda.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

data class NavTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

private val NavHeight = 64.dp
private val NavShape = RoundedCornerShape(32.dp)
private val NavItemSpacing = 6.dp
private val NavShadow = 14.dp

@Composable
fun ExpressiveNavigationBar(
    tabs: List<NavTab>,
    selectedRoute: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val dark = cs.surface.luminance() < 0.5f
    val haptic = LocalHapticFeedback.current
    val dragTargets = remember { NavDragTargets() }
    val navContainer = if (dark) cs.surfaceContainerHigh else cs.surfaceContainer

    Surface(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 18.dp)
            .height(NavHeight)
            .then(
                if (GlassSupported) {
                    Modifier.glass(shape = NavShape, tint = navContainer.copy(alpha = GlassDefaults.CardTint))
                } else {
                    Modifier.shadow(
                        NavShadow,
                        NavShape,
                        ambientColor = Color.Black.copy(alpha = 0.25f),
                        spotColor = Color.Black.copy(alpha = 0.25f),
                    )
                }
            )
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        shape = NavShape,
        color = glassOr(navContainer),
    ) {
        Row(
            modifier = Modifier
                .onPlaced { dragTargets.row = it }
                .pointerInput(Unit) {
                    fun pick(x: Float) {
                        val target = dragTargets.at(x) ?: return
                        if (!target.selected) {
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            dragTargets.markSelected(target)
                            target.select()
                        }
                    }
                    detectHorizontalDragGestures(
                        onDragStart = { pick(it.x) },
                        onHorizontalDrag = { change, _ -> pick(change.position.x) },
                    )
                }
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(NavItemSpacing),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val selected = tab.route == selectedRoute
                KestrelNavButton(
                    label = tab.label,
                    icon = tab.icon,
                    selected = selected,
                    modifier = Modifier.onPlaced(dragTargets.track(tab.route, selected) { onSelect(tab.route) }),
                    onClick = { onSelect(tab.route) },
                )
            }
        }
    }
}

private class NavDragTargets {
    class Target(var span: ClosedFloatingPointRange<Float>?, var selected: Boolean, var select: () -> Unit)
    var row: LayoutCoordinates? = null
    private val targets = mutableMapOf<String, Target>()
    fun at(x: Float): Target? = targets.values.firstOrNull { it.span?.contains(x) == true }
    fun markSelected(target: Target) {
        targets.values.forEach { it.selected = it === target }
    }
    fun track(key: String, selected: Boolean, select: () -> Unit): (LayoutCoordinates) -> Unit {
        val target = targets.getOrPut(key) { Target(null, selected, select) }
        target.selected = selected
        target.select = select
        return { c ->
            row?.takeIf { it.isAttached }?.localPositionOf(c, Offset.Zero)?.x?.let { x ->
                target.span = x..(x + c.size.width)
            }
        }
    }
}

/*
 * KestrelNavButton is adapted from Kestrel's NavButton (feature/home/HomeScreen.kt):
 *
 * Copyright (c) 2026 draumaz
 * Copyright (c) 2026 Benny Barak
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy of this software
 * and associated documentation files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use, copy, modify, merge, publish,
 * distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */

@Composable
private fun KestrelNavButton(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cs = MaterialTheme.colorScheme
    val contentColor by animateColorAsState(
        if (selected) cs.onPrimary else cs.onSurfaceVariant,
        MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "navFg",
    )
    val pillColor by animateColorAsState(
        if (selected) cs.primary else cs.primary.copy(alpha = 0f),
        MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "navBg",
    )
    Row(
        modifier
            .pressScale(interactionSource)
            .height(48.dp)
            .clip(CircleShape)
            .background(pillColor)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = ripple(),
                role = Role.Tab,
                onClick = onClick,
            )
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
            .padding(horizontal = if (selected) 18.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, if (selected) null else label, Modifier.size(24.dp), tint = contentColor)
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
