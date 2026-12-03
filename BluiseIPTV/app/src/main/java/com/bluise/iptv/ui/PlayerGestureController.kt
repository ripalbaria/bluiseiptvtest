package com.bluise.iptv.ui

import android.app.Activity
import android.media.AudioManager
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

class PlayerGestureController(
    private val activity: Activity,
    private val audioManager: AudioManager,
    private val onShowInfo: (String) -> Unit,
    private val onSingleTap: () -> Unit
) {
    fun attach(target: View?) {
        if (target == null) return
        var accumulatedVolumeChange = 0f

        val gestureDetector = GestureDetector(
            activity,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean {
                    accumulatedVolumeChange = 0f
                    return true
                }

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (e1 == null) return false
                    val screenWidth = activity.resources.displayMetrics.widthPixels
                    val safeMargin = 100f
                    if (e1.x < safeMargin || e1.x > (screenWidth - safeMargin)) {
                        return false
                    }

                    if (e1.x < screenWidth / 2) {
                        val sensitivity = 700f
                        val lp = activity.window.attributes
                        val change = distanceY / sensitivity
                        val newBright = (lp.screenBrightness + change).coerceIn(0.01f, 1.0f)
                        lp.screenBrightness = newBright
                        activity.window.attributes = lp
                        onShowInfo(" ${(newBright * 100).toInt()}%")
                    } else {
                        val volSensitivity = 50f
                        accumulatedVolumeChange += distanceY
                        if (kotlin.math.abs(accumulatedVolumeChange) > volSensitivity) {
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                            val change = if (accumulatedVolumeChange > 0) 1 else -1
                            val newVol = (currentVol + change).coerceIn(0, maxVol)
                            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, 0)
                            val percent = (newVol.toFloat() / maxVol.toFloat() * 100).toInt()
                            onShowInfo(" $percent%")
                            accumulatedVolumeChange = 0f
                        }
                    }
                    return true
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    onSingleTap()
                    return true
                }
            }
        )

        target.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }
}
