package com.xlinetv.app.ui

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.widget.NestedScrollView

/**
 * TV-friendly NestedScrollView that keeps Android's native focus chain 100% intact
 * (calling super.requestChildFocus so mFocused is always valid!) while neutralizing
 * NestedScrollView's instant scrollToChild() jump by returning 0 from
 * computeScrollDeltaToGetChildRectOnScreen(), then smoothly driving scrollY with ObjectAnimator.
 */
class TvSmoothScrollView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : NestedScrollView(context, attrs, defStyleAttr) {

    private val marginPx = (18 * context.resources.displayMetrics.density).toInt()
    private val scrollInterpolator = DecelerateInterpolator(1.6f)
    private var scrollAnim: ObjectAnimator? = null
    private var targetScrollY: Int = 0

    fun animateScrollBy(dy: Int, durationMs: Long = 340L) {
        val base = if (scrollAnim?.isRunning == true) targetScrollY else scrollY
        animateScrollTo(base + dy, durationMs)
    }

    fun animateScrollTo(y: Int, durationMs: Long = 360L) {
        val contentH = getChildAt(0)?.height ?: 0
        val maxScroll = (contentH - height).coerceAtLeast(0)
        val clamped = y.coerceIn(0, maxScroll)
        if (clamped == scrollY && scrollAnim?.isRunning != true) return
        targetScrollY = clamped
        scrollAnim?.cancel()
        scrollAnim = ObjectAnimator.ofInt(this, "scrollY", scrollY, clamped).apply {
            duration = durationMs
            interpolator = scrollInterpolator
            start()
        }
    }

    // Neutralize NestedScrollView's internal instant scrollToChild() -> scrollBy()
    override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect?): Int = 0

    override fun requestChildFocus(child: View, focused: View?) {
        // Always call super so ViewGroup.mFocused updates properly and D-Pad key routing never breaks!
        super.requestChildFocus(child, focused)
        if (focused != null && height > 0) {
            scrollToFocusedSmoothly(focused)
        }
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
        if (height <= 0) return false
        val rect = Rect(rectangle)
        offsetDescendantRectToMyCoords(child, rect)
        return animateRectIntoView(rect)
    }

    private fun scrollToFocusedSmoothly(focused: View) {
        val rect = Rect(0, 0, focused.width, focused.height)
        offsetDescendantRectToMyCoords(focused, rect)
        animateRectIntoView(rect)
    }

    private fun animateRectIntoView(rect: Rect): Boolean {
        val rectH = rect.height()
        // If focused section itself is taller than viewport (long article), never yank scroll backward
        if (rectH <= 0 || rectH >= height - marginPx * 2) return false

        val baseY = if (scrollAnim?.isRunning == true) targetScrollY else scrollY
        val visibleTop = baseY + marginPx
        val visibleBottom = baseY + height - marginPx
        val dy = when {
            rect.top < visibleTop -> rect.top - visibleTop
            rect.bottom > visibleBottom -> rect.bottom - visibleBottom
            else -> 0
        }
        if (dy != 0) {
            animateScrollTo(baseY + dy, 360L)
            return true
        }
        return false
    }
}
