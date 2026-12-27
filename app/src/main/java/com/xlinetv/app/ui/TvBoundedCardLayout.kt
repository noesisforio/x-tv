package com.xlinetv.app.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout

/**
 * LinearLayout with a hard maximum height cap so a single TV feed card
 * can never exceed the visible RecyclerView viewport height.
 */
class TvBoundedCardLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

    var maxHeightPx: Int = 0
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val cap = maxHeightPx
        val boundedHeightSpec = if (cap > 0) {
            val mode = MeasureSpec.getMode(heightMeasureSpec)
            val size = MeasureSpec.getSize(heightMeasureSpec)
            if (mode == MeasureSpec.UNSPECIFIED || size > cap) {
                MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST)
            } else {
                heightMeasureSpec
            }
        } else {
            heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, boundedHeightSpec)
    }
}
