package com.bluise.iptv.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Handles remote 0-9 digit entry from any non-input screen in MainActivity,
 * showing a top-right OSD preview and launching the matching "jio_remote" channel
 * after 1.2s (or immediately on OK/Enter).
 */
class RemoteNumberZapper(
    activity: Activity,
    private val handler: Handler,
    private val previewChannelNameProvider: (Int) -> String?,
    private val onCommitNumber: (Int) -> Unit
) {

    private var digitBuffer = ""
    private val commitRunnable = Runnable { commitNow() }

    private val osdContainer: LinearLayout
    private val tvNumber: TextView
    private val tvPreviewName: TextView

    init {
        val density = activity.resources.displayMetrics.density
        val padH = (18 * density).toInt()
        val padV = (10 * density).toInt()

        tvNumber = TextView(activity).apply {
            setTextColor(Color.parseColor("#FFC107"))
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.END
        }

        tvPreviewName = TextView(activity).apply {
            setTextColor(Color.parseColor("#E0E0E0"))
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.END
        }

        osdContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f * density
                setColor(Color.parseColor("#E6141414"))
                setStroke((2 * density).toInt().coerceAtLeast(1), Color.parseColor("#FFC107"))
            }
            elevation = 12f * density
            visibility = View.GONE
            addView(tvNumber)
            addView(tvPreviewName)
        }

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, (42 * density).toInt(), (36 * density).toInt(), 0)
        }
        activity.findViewById<ViewGroup>(android.R.id.content)?.addView(osdContainer, params)
    }

    fun isTypingActive(): Boolean = digitBuffer.isNotEmpty()

    fun handleDispatchKeyEvent(
        event: KeyEvent,
        focusedView: View?,
        isInPip: Boolean,
        hasTargetPlaylist: Boolean
    ): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false

        if (isTypingActive()) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    clear()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    commitNow()
                    return true
                }
                KeyEvent.KEYCODE_DEL -> {
                    backspace()
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_UP,
                KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_PAGE_UP,
                KeyEvent.KEYCODE_PAGE_DOWN -> clear()
            }
        }

        val digit = mapKeyCodeToDigitChar(event.keyCode) ?: return false
        if (!canInterceptRemoteDigits(focusedView, isInPip, hasTargetPlaylist)) {
            return false
        }
        if (event.repeatCount > 0) return true

        onDigitPressed(digit)
        return true
    }

    fun clear() {
        handler.removeCallbacks(commitRunnable)
        digitBuffer = ""
        osdContainer.visibility = View.GONE
    }

    private fun onDigitPressed(digit: Char) {
        val next = appendDigitToBuffer(digitBuffer, digit)
        if (next.isEmpty()) return

        digitBuffer = next
        updateOsd()
        handler.removeCallbacks(commitRunnable)
        handler.postDelayed(commitRunnable, DIGIT_COMMIT_DELAY_MS)
    }

    private fun backspace() {
        if (digitBuffer.length <= 1) {
            clear()
            return
        }
        digitBuffer = digitBuffer.dropLast(1)
        updateOsd()
        handler.removeCallbacks(commitRunnable)
        handler.postDelayed(commitRunnable, DIGIT_COMMIT_DELAY_MS)
    }

    private fun updateOsd() {
        val parsed = digitBuffer.toIntOrNull()
        val preview = parsed?.let { previewChannelNameProvider(it) }
        tvNumber.text = "${digitBuffer}_"
        if (!preview.isNullOrBlank()) {
            tvPreviewName.text = preview
            tvPreviewName.visibility = View.VISIBLE
        } else {
            tvPreviewName.text = "Not assigned"
            tvPreviewName.visibility = View.VISIBLE
        }
        osdContainer.visibility = View.VISIBLE
        osdContainer.bringToFront()
    }

    private fun commitNow() {
        handler.removeCallbacks(commitRunnable)
        val number = digitBuffer.toIntOrNull()
        digitBuffer = ""
        osdContainer.visibility = View.GONE
        if (number != null && number > 0) {
            onCommitNumber(number)
        }
    }

    companion object {
        const val DIGIT_COMMIT_DELAY_MS = 1200L
        const val MAX_DIGITS = 4

        internal fun canInterceptRemoteDigits(
            focusedView: View?,
            isInPip: Boolean,
            hasTargetPlaylist: Boolean
        ): Boolean = !isInPip && hasTargetPlaylist && focusedView !is EditText

        internal fun mapKeyCodeToDigitChar(keyCode: Int): Char? = when (keyCode) {
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> '0'
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> '1'
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> '2'
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> '3'
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> '4'
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> '5'
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> '6'
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> '7'
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> '8'
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> '9'
            else -> null
        }

        internal fun appendDigitToBuffer(currentBuffer: String, digit: Char): String {
            if (digit !in '0'..'9') return currentBuffer
            if (currentBuffer.isEmpty() && digit == '0') return ""
            if (currentBuffer.length >= MAX_DIGITS) {
                return if (digit == '0') "" else digit.toString()
            }
            return currentBuffer + digit
        }
    }
}
