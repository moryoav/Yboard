package com.yboard.keyboard.keyboard

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * The strip of suggestions for forms from the phone's autofill service (Google, a password
 * manager). It takes the toolbar's place while there's something to offer. The chips are
 * drawn by Android itself, so Yboard never sees the passwords.
 */
class AutofillBar(context: Context) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).roundToInt()

    private val row = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }
    /** Chips the service wants always visible (like Google's key icon), kept at the end. */
    private val pinnedRow = LinearLayout(context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8f), 0, dp(4f), 0)
        addView(scroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(pinnedRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> cutChips() }
    }

    val hasChips: Boolean get() = row.childCount + pinnedRow.childCount > 0

    fun setChips(chips: List<View>, pinned: List<View>) {
        row.removeAllViews()
        pinnedRow.removeAllViews()
        fun addChips(container: LinearLayout, views: List<View>) {
            for (chip in views) {
                // InlineContentView has no intrinsic size. Keep the dimensions Android gives it.
                val width = chip.layoutParams?.width ?: LayoutParams.WRAP_CONTENT
                val height = chip.layoutParams?.height ?: LayoutParams.WRAP_CONTENT
                if (width == 0 || height == 0 || chip.visibility != View.VISIBLE) continue
                (chip.parent as? ViewGroup)?.removeView(chip)
                container.addView(chip, LayoutParams(width, height).apply { marginEnd = dp(6f) })
            }
        }
        addChips(row, chips)
        addChips(pinnedRow, pinned)
        (pinnedRow.layoutParams as LayoutParams).leftMargin = if (pinnedRow.childCount > 0) dp(6f) else 0
        scroll.scrollTo(0, 0)
    }

    /**
     * Android draws the chips above this window, so the scroll view can't cut them off at its ends and long ones would run
     * under the pinned chips. Each chip gets the visible part of the row to cut itself, seen from its own corner.
     */
    private fun cutChips() {
        for (i in 0 until row.childCount) {
            val chip = row.getChildAt(i)
            val left = scroll.scrollX - row.left - chip.left
            chip.clipBounds = Rect(left, 0, left + scroll.width, chip.height)
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        cutChips()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Same height as the toolbar, so the keys don't jump.
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(dp(BAR_HEIGHT), MeasureSpec.EXACTLY))
    }
}
