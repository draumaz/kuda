package xyz.draumaz.kuda.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.Window
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.DialogWindowProvider
import kotlin.math.abs

/**
 * Window-level VIRTUAL_KEY button haptics ported from Kestrel.
 */
@SuppressLint("VisibleForTests")
object ButtonHaptics {
    val KeyTap = SemanticsPropertyKey<Unit>("KeyTapHaptic")
    private val ROLES = setOf(Role.Button, Role.Tab, Role.Checkbox, Role.Switch, Role.RadioButton, Role.DropdownList)

    fun install() {
        val previous = ViewRootForTest.onViewCreatedCallback
        ViewRootForTest.onViewCreatedCallback = { root ->
            previous?.invoke(root)
            root.view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                var watcher: TapWatcher? = null
                override fun onViewAttachedToWindow(v: View) {
                    val window = windowOf(v) ?: return
                    val cb = window.callback
                    val w = cb as? TapWatcher ?: TapWatcher(cb).also { window.callback = it }
                    w.roots += root
                    watcher = w
                }
                override fun onViewDetachedFromWindow(v: View) {
                    watcher?.roots?.remove(root)
                    watcher = null
                }
            })
        }
    }

    private fun windowOf(v: View): Window? {
        var p = v.parent
        while (p != null) {
            if (p is DialogWindowProvider) return p.window
            p = p.parent
        }
        var c: Context? = v.context
        while (c is ContextWrapper) {
            if (c is Activity) return c.window
            c = c.baseContext
        }
        return null
    }

    @SuppressLint("VisibleForTests")
    private class TapWatcher(private val inner: Window.Callback) : Window.Callback by inner {
        val roots = mutableListOf<ViewRootForTest>()
        private var downX = 0f
        private var downY = 0f
        private var tap = false

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            runCatching { watch(e) }
            return inner.dispatchTouchEvent(e)
        }

        private fun watch(e: MotionEvent) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    tap = roots.isNotEmpty()
                }
                MotionEvent.ACTION_MOVE -> if (tap) {
                    val slop = ViewConfiguration.get(roots.first().view.context).scaledTouchSlop
                    if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) tap = false
                }
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> tap = false
                MotionEvent.ACTION_UP -> {
                    if (tap && e.eventTime - e.downTime < ViewConfiguration.getLongPressTimeout()) {
                        for (root in roots.asReversed()) {
                            val view = root.view
                            if (!view.isAttachedToWindow || !view.isShown) continue
                            val at = IntArray(2).also(view::getLocationOnScreen)
                            val x = e.rawX - at[0]
                            val y = e.rawY - at[1]
                            if (x < 0 || y < 0 || x > view.width || y > view.height) continue
                            feedbackFor(root, x, y)?.let(view::performHapticFeedback)
                            break
                        }
                    }
                    tap = false
                }
            }
        }

        private fun feedbackFor(root: ViewRootForTest, x: Float, y: Float): Int? {
            val (node, inheritedKeyTap) = topmostClickable(root.semanticsOwner.unmergedRootSemanticsNode, Offset(x, y)) ?: return null
            val c = node.config
            if (SemanticsProperties.Disabled in c) return null
            if (inheritedKeyTap || KeyTap in c) return HapticFeedbackConstants.VIRTUAL_KEY
            val role = c.getOrNull(SemanticsProperties.Role) ?: return null
            if (role !in ROLES) return null
            return HapticFeedbackConstants.VIRTUAL_KEY
        }

        private fun topmostClickable(
            node: SemanticsNode,
            at: Offset,
            inheritedKeyTap: Boolean = false,
        ): Pair<SemanticsNode, Boolean>? {
            if (!node.layoutInfo.isPlaced) return null
            val keyTap = inheritedKeyTap || KeyTap in node.config
            var hit: Pair<SemanticsNode, Boolean>? =
                if (SemanticsActions.OnClick in node.config && node.touchBoundsInRoot.contains(at)) node to keyTap else null
            for (child in node.children) topmostClickable(child, at, keyTap)?.let { hit = it }
            return hit
        }
    }
}

fun Modifier.keyTapHaptic(): Modifier = semantics { this[ButtonHaptics.KeyTap] = Unit }
