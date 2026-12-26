package com.xlinetv.app.ui

import android.content.Context
import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * Smart TV LinearLayoutManager:
 * - Never clips the top/author of a focused card (even tall cards align cleanly to top padding).
 * - Frames normal cards comfortably in full view without abrupt half-screen cuts.
 */
class TvLinearLayoutManager(context: Context) : LinearLayoutManager(context, VERTICAL, false) {

    private val edgeMarginPx = (14 * context.resources.displayMetrics.density).toInt()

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
            if (focusH >= parentH - edgeMarginPx * 2) {
                // Focused sub-view itself is taller than the screen (e.g., long article):
                // Never yank scroll back to top while user is reading downwards; only bring into view if off-screen.
                when {
                    focusBottom < edgeMarginPx * 3 -> focusBottom - parentH / 2
                    focusTop > parentH - edgeMarginPx * 3 -> focusTop - edgeMarginPx
                    else -> 0
                }
            } else {
                val desiredTop = ((parentH - focusH) / 2).coerceAtLeast(edgeMarginPx)
                val targetTop = desiredTop.coerceAtMost((parentH - focusH - edgeMarginPx).coerceAtLeast(edgeMarginPx))
                when {
                    focusTop < edgeMarginPx -> focusTop - edgeMarginPx
                    focusBottom > parentH - edgeMarginPx -> focusBottom - (parentH - edgeMarginPx)
                    childH > parentH -> focusTop - targetTop
                    else -> 0
                }
            }
        } else if (childH >= parentH - edgeMarginPx * 2) {
            // Tall whole-card focus: align its top cleanly near the top so header/text are never cut off
            child.top - edgeMarginPx
        } else {
            // Normal card: softly center, clamped so neither top nor bottom clips
            val desiredTop = ((parentH - childH) / 2).coerceAtLeast(edgeMarginPx)
            val targetTop = desiredTop.coerceAtMost(parentH - childH - edgeMarginPx)
            child.top - targetTop
        }

        if (dy != 0) {
            if (immediate) parent.scrollBy(0, dy)
            else parent.smoothScrollBy(0, dy)
            return true
        }
        return false
    }
}
