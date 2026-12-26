package com.xlinetv.app.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

/**
 * Smart 2-Column Waterfall LayoutManager for Android TV:
 * - Never clips the top/author of a focused waterfall tile.
 * - Uses crisp 220ms smooth scrolling tuned for continuous D-Pad hold without lag.
 * - Prefetches upcoming cards during GPU idle gap to eliminate scroll jank.
 */
class TvStaggeredGridLayoutManager(
    context: Context,
    spanCount: Int = 2
) : StaggeredGridLayoutManager(spanCount, VERTICAL) {

    private val edgeMarginPx = (14 * context.resources.displayMetrics.density).toInt()
    private val scrollInterpolator = DecelerateInterpolator(1.35f)

    init {
        gapStrategy = GAP_HANDLING_NONE
        isItemPrefetchEnabled = true
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView,
        child: View,
        rect: Rect,
        immediate: Boolean,
        focusedChildVisible: Boolean
    ): Boolean {
        val parentH = parent.height
        if (parentH <= 0) return false

        val childH = child.height
        val focusH = rect.height()
        val isSubViewFocus = focusH in 1 until (childH - 24)

        val dy = if (isSubViewFocus) {
            val focusTop = child.top + rect.top
            val focusBottom = child.top + rect.bottom
            when {
                focusTop < edgeMarginPx -> focusTop - edgeMarginPx
                focusBottom > parentH - edgeMarginPx -> focusBottom - (parentH - edgeMarginPx)
                else -> 0
            }
        } else if (childH >= parentH - edgeMarginPx * 2) {
            child.top - edgeMarginPx
        } else {
            val desiredTop = ((parentH - childH) / 2).coerceAtLeast(edgeMarginPx)
            val targetTop = desiredTop.coerceAtMost(parentH - childH - edgeMarginPx)
            child.top - targetTop
        }

        if (dy != 0) {
            if (immediate) parent.scrollBy(0, dy)
            else parent.smoothScrollBy(0, dy, scrollInterpolator, 220)
            return true
        }
        return false
    }

    override fun onFocusSearchFailed(
        focused: View,
        direction: Int,
        recycler: RecyclerView.Recycler,
        state: RecyclerView.State
    ): View? {
        // First let StaggeredGridLayoutManager lay out any recycled off-screen items in that direction!
        val next = super.onFocusSearchFailed(focused, direction, recycler, state)
        if (next != null) return next
        // Only if nothing could be laid out yet, keep UP/DOWN focus inside the feed
        if (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP) {
            return focused
        }
        return null
    }
}
