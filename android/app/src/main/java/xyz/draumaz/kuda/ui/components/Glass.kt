package xyz.draumaz.kuda.ui.components

import android.annotation.SuppressLint
import android.graphics.RecordingCanvas
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.draw
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Android 17 QPR2 frosted backdrop glass (ported from Sustenance/Lexeme/Nickel).
 * Falls back cleanly to tonal container fills on API 31–36.
 */
val GlassSupported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
    Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.CINNAMON_BUN_2

object GlassDefaults {
    val Blur = 24.dp
    const val CardTint = 0.56f
}

private val DefaultBlur: () -> Dp = { GlassDefaults.Blur }

fun Modifier.glass(
    shape: Shape,
    tint: Color,
    fallback: Color = tint,
    blur: () -> Dp = DefaultBlur,
): Modifier = this then GlassElement(shape, tint, fallback, blur)

fun glassOr(solid: Color): Color = if (GlassSupported) Color.Transparent else solid

private data class GlassElement(
    val shape: Shape,
    val tint: Color,
    val fallback: Color,
    val blur: () -> Dp,
) : ModifierNodeElement<GlassNode>() {
    override fun create() = GlassNode(shape, tint, fallback, blur)
    override fun update(node: GlassNode) {
        node.shape = shape
        node.tint = tint
        node.fallback = fallback
        node.blur = blur
        node.invalidateDraw()
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "glass"
        properties["shape"] = shape
        properties["tint"] = tint
    }
}

private class GlassNode(
    var shape: Shape,
    var tint: Color,
    var fallback: Color,
    var blur: () -> Dp,
) : Modifier.Node(), DrawModifierNode {
    private var renderNode: RenderNode? = null
    private var lastBlurPx = -1f
    private var cachedSize = Size.Unspecified
    private var cachedDirection: LayoutDirection? = null
    private var cachedShape: Shape? = null
    private var cachedOutline: Outline? = null
    private var appliedOutline: Outline? = null

    override fun onDetach() {
        renderNode?.discardDisplayList()
        renderNode = null
        lastBlurPx = -1f
        cachedSize = Size.Unspecified
        cachedDirection = null
        cachedShape = null
        cachedOutline = null
        appliedOutline = null
    }

    @SuppressLint("NewApi")
    override fun ContentDrawScope.draw() {
        val shapeOutline = if (cachedOutline != null && cachedSize == size && cachedDirection == layoutDirection && cachedShape == shape) {
            cachedOutline!!
        } else {
            shape.createOutline(size, layoutDirection, this).also {
                cachedSize = size
                cachedDirection = layoutDirection
                cachedShape = shape
                cachedOutline = it
            }
        }
        val target = drawContext.canvas.nativeCanvas
        if (!GlassSupported || target !is RecordingCanvas || size.isEmpty()) {
            drawOutline(shapeOutline, fallback)
            drawContent()
            return
        }
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        val rn = renderNode ?: RenderNode("glass").also { renderNode = it }
        rn.setPosition(0, 0, w, h)
        if (shapeOutline !== appliedOutline) {
            applyOutline(rn, shapeOutline)
            appliedOutline = shapeOutline
        }
        val blurPx = blur().toPx().coerceAtLeast(0f)
        if (blurPx != lastBlurPx) {
            rn.setBackdropRenderEffect(
                if (blurPx < 0.5f) null
                else RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            )
            lastBlurPx = blurPx
        }
        val content = this
        val recording = rn.beginRecording(w, h)
        try {
            draw(this, layoutDirection, androidx.compose.ui.graphics.Canvas(recording), size) {
                drawOutline(shapeOutline, tint)
                content.drawContent()
            }
        } finally {
            rn.endRecording()
        }
        target.drawRenderNode(rn)
    }

    @SuppressLint("NewApi")
    private fun applyOutline(rn: RenderNode, outline: Outline) {
        val platform = android.graphics.Outline()
        when (outline) {
            is Outline.Rectangle -> platform.setRect(
                outline.rect.left.roundToInt(), outline.rect.top.roundToInt(),
                outline.rect.right.roundToInt(), outline.rect.bottom.roundToInt(),
            )
            is Outline.Rounded -> {
                val r = outline.roundRect
                if (r.topLeftCornerRadius == r.topRightCornerRadius &&
                    r.topLeftCornerRadius == r.bottomLeftCornerRadius &&
                    r.topLeftCornerRadius == r.bottomRightCornerRadius
                ) {
                    platform.setRoundRect(
                        r.left.roundToInt(), r.top.roundToInt(),
                        r.right.roundToInt(), r.bottom.roundToInt(),
                        r.topLeftCornerRadius.x,
                    )
                } else {
                    platform.setPath(androidx.compose.ui.graphics.Path().apply { addRoundRect(r) }.asAndroidPath())
                }
            }
            is Outline.Generic -> platform.setPath(outline.path.asAndroidPath())
        }
        rn.setOutline(platform)
        rn.clipToOutline = true
    }
}
