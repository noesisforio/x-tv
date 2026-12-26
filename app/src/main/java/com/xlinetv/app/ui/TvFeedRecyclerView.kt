package com.xlinetv.app.ui

import android.content.Context
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

/**
 * TV-dedicated RecyclerView for 2-column waterfall feeds:
 * - Smoothly paces rapid continuous D-Pad UP/DOWN holds (~115ms cadence) so key bursts
 *   glide at 60fps instead of piling up 10+ FocusFinder & ViewHolder inflations in one frame.
 * - Detects rapid continuous scrolling via [onFastScrollChanged] so the adapter can pause
 *   uncached background image/translation churn until the user settles.
 * - UP / DOWN keys ALWAYS stay inside the feed while content remains; only at the very top
 *   does pressing UP invoke [onReachTopUp].
 */
class TvFeedRecyclerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : RecyclerView(context, attrs, defStyleAttr) {

    var onReachTopUp: (() -> View?)? = null
    var onFastScrollChanged: ((Boolean) -> Unit)? = null

    private var lastVerticalKeyMs = 0L
    private var fastScrolling = false

    private val endFastScrollRunnable = Runnable {
        if (fastScrolling) {
            fastScrolling = false
            onFastScrollChanged?.invoke(false)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN || event.keyCode == KeyEvent.KEYCODE_DPAD_UP)
        ) {
            val now = SystemClock.uptimeMillis()
            val delta = now - lastVerticalKeyMs
            // Smooth cadence cap during rapid continuous hold so frames never pile up
            if (delta < 115L) {
                if (!fastScrolling) {
                    fastScrolling = true
                    onFastScrollChanged?.invoke(true)
                }
                removeCallbacks(endFastScrollRunnable)
                postDelayed(endFastScrollRunnable, 180L)
                return true
            }
            if (event.repeatCount > 0 || delta < 220L) {
                if (!fastScrolling) {
                    fastScrolling = true
                    onFastScrollChanged?.invoke(true)
                }
                removeCallbacks(endFastScrollRunnable)
                postDelayed(endFastScrollRunnable, 180L)
            }
            lastVerticalKeyMs = now
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(endFastScrollRunnable)
        fastScrolling = false
        super.onDetachedFromWindow()
    }

    fun isAtVeryTop(): Boolean {
        if (!canScrollVertically(-1)) return true
        val lm = layoutManager as? StaggeredGridLayoutManager ?: return false
        val first = IntArray(lm.spanCount)
        lm.findFirstVisibleItemPositions(first)
        val minPos = first.filter { it != NO_POSITION }.minOrNull() ?: return true
        if (minPos > 0) return false
        val firstView = lm.findViewByPosition(0) ?: return false
        return firstView.top >= paddingTop - 8
    }

    override fun focusSearch(focused: View, direction: Int): View? {
        val result = super.focusSearch(focused, direction)
        val staysInside = result != null && result !== focused && isDescendant(result)

        return when (direction) {
            View.FOCUS_UP -> {
                if (staysInside) {
                    result
                } else if (!isAtVeryTop()) {
                    smoothScrollBy(0, -(height * 0.45f).toInt().coerceAtLeast(180))
                    focused
                } else {
                    onReachTopUp?.invoke() ?: focused
                }
            }
            View.FOCUS_DOWN -> {
                if (staysInside) {
                    result
                } else {
                    if (canScrollVertically(1)) {
                        smoothScrollBy(0, (height * 0.45f).toInt().coerceAtLeast(180))
                    }
                    focused
                }
            }
            View.FOCUS_LEFT, View.FOCUS_RIGHT -> {
                if (staysInside) result else focused
            }
            else -> result
        }
    }

    private fun isDescendant(view: View): Boolean {
        var p = view.parent
        while (p is View) {
            if (p === this) return true
            p = p.parent
        }
        return false
    }
}
