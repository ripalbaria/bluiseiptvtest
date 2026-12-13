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

    init {
        isItemPrefetchEnabled = true
        initialPrefetchItemCount = 6
    }

    override fun calculateExtraLayoutSpace(
        state: RecyclerView.State,
        extraLayoutSpace: IntArray
    ) {
        // Keep zero extra pre-bind above and only ~1 row below so continuous D-pad holds
        // bind smoothly without forcing offscreen heavy EPG rows on every scroll step.
        extraLayoutSpace[0] = EXTRA_ABOVE_PX
        extraLayoutSpace[1] = EXTRA_BELOW_PX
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
        private const val EXTRA_ABOVE_PX = 0
        private const val EXTRA_BELOW_PX = 180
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
