package com.bluise.iptv.ui

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.util.Rational
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle

/**
 * Coordinates Picture-in-Picture entry, RemoteAction play/pause controls,
 * and immediate audio shutdown when the PiP window is dismissed.
 */
class PipController(
    private val activity: AppCompatActivity,
    private val handler: Handler,
    private val isPlaybackActive: () -> Boolean,
    private val onTogglePlayPause: () -> Unit,
    private val onPauseForBackground: () -> Unit
) {

    companion object {
        private const val ACTION_PIP_PLAY_PAUSE = "com.bluise.iptv.ACTION_PIP_PLAY_PAUSE"
        private const val REQUEST_PIP_PLAY_PAUSE = 101
    }

    private var isReceiverRegistered = false

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_PLAY_PAUSE) {
                onTogglePlayPause()
            }
        }
    }

    private val pipDismissCheckRunnable = Runnable {
        if (!isInPictureInPictureMode() &&
            !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        ) {
            onPauseForBackground()
        }
    }

    fun register() {
        if (isReceiverRegistered) return
        ContextCompat.registerReceiver(
            activity,
            pipReceiver,
            IntentFilter(ACTION_PIP_PLAY_PAUSE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        isReceiverRegistered = true
    }

    fun unregister() {
        cancelPendingDismissCheck()
        if (!isReceiverRegistered) return
        runCatching { activity.unregisterReceiver(pipReceiver) }
        isReceiverRegistered = false
    }

    fun cancelPendingDismissCheck() {
        handler.removeCallbacks(pipDismissCheckRunnable)
    }

    fun isInPictureInPictureMode(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && activity.isInPictureInPictureMode
    }

    fun onUserLeaveHint(isChannelScreenVisible: Boolean) {
        if (isPlaybackActive() && isChannelScreenVisible && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                activity.enterPictureInPictureMode(buildPipParams())
            }
        }
    }

    fun updatePipParamsIfInPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity.isInPictureInPictureMode) {
            runCatching { activity.setPictureInPictureParams(buildPipParams()) }
        }
    }

    fun handlePipModeChanged(
        isInPiP: Boolean,
        newConfig: Configuration,
        onEnterPipUi: () -> Unit,
        onExitPipUi: () -> Unit,
        onShowControls: () -> Unit
    ) {
        if (isInPiP) {
            cancelPendingDismissCheck()
            onEnterPipUi()
            activity.supportActionBar?.hide()
        } else {
            onExitPipUi()
            if (activity.lifecycle.currentState == Lifecycle.State.CREATED) {
                // PiP window dismissed (X button) -> stop audio immediately
                onPauseForBackground()
            } else {
                // If OEM delays CREATED/onStop during PiP dismiss, pause within 200ms unless resumed
                handler.removeCallbacks(pipDismissCheckRunnable)
                handler.postDelayed(pipDismissCheckRunnable, 200)
                onShowControls()
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(): PictureInPictureParams {
        val isActive = isPlaybackActive()
        val iconRes = if (isActive) {
            android.R.drawable.ic_media_pause
        } else {
            android.R.drawable.ic_media_play
        }
        val label = if (isActive) "Pause" else "Play"
        val pendingIntent = PendingIntent.getBroadcast(
            activity,
            REQUEST_PIP_PLAY_PAUSE,
            Intent(ACTION_PIP_PLAY_PAUSE).setPackage(activity.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val action = RemoteAction(
            Icon.createWithResource(activity, iconRes),
            label,
            label,
            pendingIntent
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(listOf(action))
            .build()
    }
}
