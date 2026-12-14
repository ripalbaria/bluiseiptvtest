package com.bluise.iptv.ui

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * TV-friendly LinearLayoutManager that pre-lays out offscreen rows and keeps D-pad
 * UP/DOWN navigation clamped cleanly inside the RecyclerView during continuous key holds
 * instead of losing focus back to the top or container.
 */
class TvFocusLinearLayoutManager(context: Context) :
    LinearLayoutManager(context, VERTICAL, false) {

    private val rowStepEstimatePx: Int =
        (ESTIMATED_ROW_HEIGHT_DP * context.resources.displayMetrics.density).toInt().coerceAtLeast(180)

    init {
        isItemPrefetchEnabled = true
        initialPrefetchItemCount = 4
    }

    override fun calculateExtraLayoutSpace(
        state: RecyclerView.State,
        extraLayoutSpace: IntArray
    ) {
        // Density-aware lookahead (~1 row above, ~2 rows below) so continuous D-pad holds
        // always find the next row already laid out without triggering scroll+post jumps.
        extraLayoutSpace[0] = rowStepEstimatePx
        extraLayoutSpace[1] = rowStepEstimatePx * 2
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (direction != View.FOCUS_DOWN && direction != View.FOCUS_UP) {
            return super.onInterceptFocusSearch(focused, direction)
        }
        val itemView = findContainingItemView(focused)
            ?: return super.onInterceptFocusSearch(focused, direction)
        val pos = getPosition(itemView)
        if (pos == RecyclerView.NO_POSITION) {
            return super.onInterceptFocusSearch(focused, direction)
        }

        val targetPos = resolveNextFocusPosition(pos, direction, itemCount)
        if (targetPos == LEAVE_LIST_UP) {
            return null
        }
        if (targetPos == pos) {
            return itemView
        }

        val targetView = findViewByPosition(targetPos)
        if (targetView != null && targetView.isFocusable) {
            return targetView
        }

        scrollToPosition(targetPos)
        focused.post { findViewByPosition(targetPos)?.requestFocus() }
        return itemView
    }

    companion object {
        private const val ESTIMATED_ROW_HEIGHT_DP = 115
        internal const val LEAVE_LIST_UP = -1

        internal fun resolveNextFocusPosition(
            currentPosition: Int,
            direction: Int,
            itemCount: Int
        ): Int {
            if (itemCount <= 0 || currentPosition < 0) return LEAVE_LIST_UP
            return when (direction) {
                View.FOCUS_DOWN -> (currentPosition + 1).coerceAtMost(itemCount - 1)
                View.FOCUS_UP -> if (currentPosition > 0) currentPosition - 1 else LEAVE_LIST_UP
                else -> currentPosition
            }
        }
    }
}
