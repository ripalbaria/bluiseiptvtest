package com.bluise.iptv.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.bluise.iptv.R
import com.bluise.iptv.TvManager
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.ChannelNumberStore
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.EpgProgram
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages player HUD views, seekbar updates, EPG strip display,
 * gesture/channel info overlays, bitrate badge, and auto-hide timers.
 */
@OptIn(UnstableApi::class)
class PlayerHudController(
    private val activity: AppCompatActivity,
    private val handler: Handler
) {

    var playerContainer: FrameLayout? = null
        private set
    var controlsContainer: RelativeLayout? = null
        private set
    var btnFullscreen: Button? = null
        private set
    var customSeekbar: SeekBar? = null
        private set
    var tvCurrentTime: TextView? = null
        private set
    var tvTotalDuration: TextView? = null
        private set
    var btnScale: Button? = null
        private set
    var btnQuality: Button? = null
        private set
    var btnPlay: Button? = null
        private set
    var btnRew: Button? = null
        private set
    var btnFwd: Button? = null
        private set
    var btnBack: Button? = null
        private set
    var btnCatchupAction: Button? = null
        private set

    private var epgStripLayout: LinearLayout? = null
    private var epgChannelLogo: ImageView? = null
    private var epgChannelName: TextView? = null
    private var epgCurrentTime: TextView? = null
    private var epgCurrentProgress: ProgressBar? = null
    private var epgCurrentTitle: TextView? = null
    private var epgNextTime: TextView? = null
    private var epgNextTitle: TextView? = null

    private var infoText: TextView? = null
    private var channelNameOverlay: TextView? = null
    private var debugText: TextView? = null

    private var updateSeekRunnable: Runnable? = null
    private val osdTimeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    private var lastStripChannelKey: String? = null
    private var lastStripLogoUrl: String? = null
    private var lastStripLogoLoaded: Boolean = false
    private var lastStripCurrentShow: EpgProgram? = null
    private var lastStripNextShow: EpgProgram? = null
    private var lastStripEpgLoaded: Boolean = false
    private var hasCachedLiveStrip: Boolean = false

    private var playerProvider: () -> Player? = { null }
    private var channelProvider: () -> Channel? = { null }
    private var channelNumberProvider: (Channel) -> Int? = { null }
    private var catchupProgramProvider: () -> EpgProgram? = { null }
    private var isFullscreenProvider: () -> Boolean = { false }
    private var onCatchupActionClick: () -> Unit = {}

    val hideControlsRunnable = Runnable {
        controlsContainer?.visibility = View.GONE
        debugText?.visibility = View.GONE
        updateSeekRunnable?.let { handler.removeCallbacks(it) }
    }

    private val hideInfoRunnable = Runnable { infoText?.visibility = View.GONE }
    private val hideChannelNameRunnable = Runnable { channelNameOverlay?.visibility = View.GONE }

    fun bind(
        playerView: PlayerView?,
        playerProvider: () -> Player?,
        channelProvider: () -> Channel?,
        channelNumberProvider: (Channel) -> Int? = { null },
        catchupProgramProvider: () -> EpgProgram?,
        isFullscreenProvider: () -> Boolean,
        onSeekTo: (Long) -> Unit,
        onToggleFullscreen: () -> Unit,
        onOpenTrackDialog: () -> Unit,
        onTogglePlayPause: () -> Unit,
        onPrevChannel: () -> Unit,
        onNextChannel: () -> Unit,
        onCycleResizeMode: () -> Unit,
        onBackPressed: () -> Unit,
        onCatchupActionClick: () -> Unit
    ) {
        this.playerProvider = playerProvider
        this.channelProvider = channelProvider
        this.channelNumberProvider = channelNumberProvider
        this.catchupProgramProvider = catchupProgramProvider
        this.isFullscreenProvider = isFullscreenProvider
        this.onCatchupActionClick = onCatchupActionClick

        playerContainer = activity.findViewById(R.id.playerContainer)
        controlsContainer = activity.findViewById(R.id.controlsContainer)

        epgStripLayout = activity.findViewById(R.id.epg_strip_layout)
        epgChannelLogo = activity.findViewById(R.id.epg_channel_logo)
        epgChannelName = activity.findViewById(R.id.epg_channel_name)
        epgCurrentTime = activity.findViewById(R.id.epg_current_time)
        epgCurrentProgress = activity.findViewById(R.id.epg_current_progress)
        epgCurrentTitle = activity.findViewById(R.id.epg_current_title)
        epgNextTime = activity.findViewById(R.id.epg_next_time)
        epgNextTitle = activity.findViewById(R.id.epg_next_title)

        btnFullscreen = activity.findViewById(R.id.btnFullscreen)
        btnScale = activity.findViewById(R.id.btnScale)
        btnQuality = activity.findViewById(R.id.btnQuality)
        btnBack = activity.findViewById(R.id.btnBackToPlaylists)
        btnCatchupAction = activity.findViewById(R.id.btnCatchupAction)
        btnCatchupAction?.setOnClickListener {
            onCatchupActionClick()
            showControls()
        }
        btnPlay = activity.findViewById(R.id.btnPlay)
        btnRew = activity.findViewById(R.id.btnRew)
        btnFwd = activity.findViewById(R.id.btnFwd)

        customSeekbar = activity.findViewById(R.id.customSeekbar)
        tvCurrentTime = activity.findViewById(R.id.tvCurrentTime)
        tvTotalDuration = activity.findViewById(R.id.tvTotalDuration)

        if (TvManager.isTvMode) {
            playerContainer?.visibility = View.GONE
        }

        setupDynamicOverlays()
        setupSeekBar(onSeekTo)
        setupPlayerButtons(
            onToggleFullscreen = onToggleFullscreen,
            onOpenTrackDialog = onOpenTrackDialog,
            onTogglePlayPause = onTogglePlayPause,
            onPrevChannel = onPrevChannel,
            onNextChannel = onNextChannel,
            onCycleResizeMode = onCycleResizeMode,
            onBackPressed = onBackPressed
        )
        setupTvFocusOrder()

        playerView?.useController = false
        playerView?.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
    }

    private fun setupDynamicOverlays() {
        infoText = TextView(activity).apply {
            setTextColor(Color.YELLOW)
            textSize = 36f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(10f, 0f, 0f, Color.BLACK)
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        playerContainer?.addView(
            infoText,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )

        channelNameOverlay = TextView(activity).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setPadding(30, 15, 30, 15)
            setBackgroundColor(Color.parseColor("#80000000"))
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        playerContainer?.addView(
            channelNameOverlay,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { gravity = Gravity.CENTER }
        )
    }

    fun ensureDebugTextAttached() {
        if (debugText == null && playerContainer != null) {
            debugText = TextView(activity).apply {
                setTextColor(Color.parseColor("#90EE90"))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setShadowLayer(5f, 0f, 0f, Color.BLACK)
                visibility = View.GONE
            }
            val params = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                setMargins(20, 20, 0, 0)
            }
            playerContainer?.addView(debugText, params)
        }
    }

    fun showDebugBitrate(info: String) {
        if (info.isEmpty() || debugText?.text == info) return
        activity.runOnUiThread {
            ensureDebugTextAttached()
            debugText?.text = info
            debugText?.visibility = View.VISIBLE
            handler.removeCallbacks(hideControlsRunnable)
            handler.postDelayed(hideControlsRunnable, 3000)
        }
    }

    private fun setupTvFocusOrder() {
        if (!TvManager.isTvMode) return
        btnScale?.nextFocusRightId = R.id.btnRew
        btnRew?.nextFocusLeftId = R.id.btnScale
        btnRew?.nextFocusRightId = R.id.btnPlay
        btnPlay?.nextFocusLeftId = R.id.btnRew
        btnPlay?.nextFocusRightId = R.id.btnFwd
        btnFwd?.nextFocusLeftId = R.id.btnPlay
        btnFwd?.nextFocusRightId = R.id.btnQuality
        btnQuality?.nextFocusLeftId = R.id.btnFwd
        btnQuality?.nextFocusRightId = R.id.btnFullscreen
        btnFullscreen?.nextFocusLeftId = R.id.btnQuality

        listOf(btnScale, btnRew, btnPlay, btnFwd, btnQuality, btnFullscreen).forEach {
            it?.nextFocusDownId = R.id.customSeekbar
        }
        customSeekbar?.nextFocusUpId = R.id.btnPlay
    }

    private fun setupPlayerButtons(
        onToggleFullscreen: () -> Unit,
        onOpenTrackDialog: () -> Unit,
        onTogglePlayPause: () -> Unit,
        onPrevChannel: () -> Unit,
        onNextChannel: () -> Unit,
        onCycleResizeMode: () -> Unit,
        onBackPressed: () -> Unit
    ) {
        btnFullscreen?.setOnClickListener {
            onToggleFullscreen()
            showControls()
        }
        btnQuality?.setOnClickListener {
            onOpenTrackDialog()
            showControls()
        }
        btnPlay?.setOnClickListener {
            onTogglePlayPause()
            showControls()
        }
        btnRew?.setOnClickListener {
            onPrevChannel()
            showControls()
        }
        btnFwd?.setOnClickListener {
            onNextChannel()
            showControls()
        }
        btnScale?.setOnClickListener {
            showControls()
            onCycleResizeMode()
        }
        btnBack?.setOnClickListener { onBackPressed() }

        val controlFocusListener = View.OnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                v.scaleX = 1.3f
                v.scaleY = 1.3f
                (v as? Button)?.setTextColor(Color.parseColor("#FFC107"))
                v.setBackgroundColor(Color.TRANSPARENT)
            } else {
                v.scaleX = 1.0f
                v.scaleY = 1.0f
                (v as? Button)?.setTextColor(Color.WHITE)
                v.setBackgroundColor(Color.TRANSPARENT)
            }
        }
        listOf(btnPlay, btnRew, btnFwd, btnScale, btnQuality, btnFullscreen).forEach {
            it?.onFocusChangeListener = controlFocusListener
        }
    }

    private fun setupSeekBar(onSeekTo: (Long) -> Unit) {
        var isUserSeeking = false
        var isTouchSeeking = false
        var remoteSeekRunnable: Runnable? = null

        customSeekbar?.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                v.scaleY = 1.6f
                v.setBackgroundColor(Color.parseColor("#33FFC107"))
            } else {
                v.scaleY = 1.0f
                v.setBackgroundColor(Color.TRANSPARENT)
            }
        }

        customSeekbar?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    tvCurrentTime?.text = formatTime(progress.toLong())
                    if (!isTouchSeeking) {
                        isUserSeeking = true
                        handler.removeCallbacks(hideControlsRunnable)
                        handler.postDelayed(hideControlsRunnable, 7000)

                        remoteSeekRunnable?.let { handler.removeCallbacks(it) }
                        remoteSeekRunnable = Runnable {
                            onSeekTo(progress.toLong())
                            isUserSeeking = false
                        }
                        handler.postDelayed(remoteSeekRunnable!!, 500)
                    }
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isTouchSeeking = true
                isUserSeeking = true
                handler.removeCallbacks(hideControlsRunnable)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isTouchSeeking = false
                isUserSeeking = false
                if (seekBar != null) {
                    onSeekTo(seekBar.progress.toLong())
                }
                showControls()
            }
        })

        updateSeekRunnable = object : Runnable {
            override fun run() {
                val p = playerProvider()
                if (p != null && controlsContainer?.visibility == View.VISIBLE) {
                    val duration = p.duration
                    val position = p.currentPosition

                    if (duration > 0 && duration != C.TIME_UNSET) {
                        val safeDuration = duration.coerceAtMost(Int.MAX_VALUE.toLong())
                        val safePosition = position.coerceIn(0L, safeDuration)
                        customSeekbar?.max = safeDuration.toInt()
                        customSeekbar?.keyProgressIncrement = 10_000
                        customSeekbar?.isEnabled = true
                        customSeekbar?.isFocusable = TvManager.isTvMode
                        tvTotalDuration?.text = formatTime(safeDuration)
                        if (!isUserSeeking) {
                            customSeekbar?.progress = safePosition.toInt()
                            tvCurrentTime?.text = formatTime(safePosition)
                        }
                    } else {
                        customSeekbar?.progress = 0
                        customSeekbar?.isEnabled = false
                        customSeekbar?.isFocusable = false
                        tvTotalDuration?.text = "00:00"
                        tvCurrentTime?.text = "00:00"
                    }

                    val ch = channelProvider()
                    val catchupProg = catchupProgramProvider()
                    updateCatchupActionButton(ch, catchupProg)
                    updateEpgStrip(ch, catchupProg)
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, 1000)
                }
            }
        }
    }

    fun updateCatchupActionButton(channel: Channel?, catchupProg: EpgProgram?) {
        val btn = btnCatchupAction ?: return
        if (TvManager.isTvMode || channel == null) {
            btn.visibility = View.GONE
            return
        }
        when {
            catchupProg != null -> {
                btn.text = "● LIVE"
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#B71C1C"))
                btn.visibility = View.VISIBLE
            }
            channel.hasCatchupSupport() &&
                EpgManager.getCurrentProgram(channel.tvgId, channel.name) != null -> {
                btn.text = "↺ Start Over"
                btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#CC2A2A2A"))
                btn.visibility = View.VISIBLE
            }
            else -> {
                btn.visibility = View.GONE
            }
        }
    }

    fun isControlsVisible(): Boolean = controlsContainer?.visibility == View.VISIBLE

    fun hideControls() {
        controlsContainer?.visibility = View.GONE
    }

    fun showControls(onFallbackTvFocus: (() -> Unit)? = null) {
        controlsContainer?.visibility = View.VISIBLE
        debugText?.visibility = View.VISIBLE
        updateCatchupActionButton(channelProvider(), catchupProgramProvider())

        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, 7000)

        updateSeekRunnable?.let {
            handler.removeCallbacks(it)
            handler.post(it)
        }

        if (TvManager.isTvMode) {
            if (isFullscreenProvider()) {
                val current = activity.currentFocus
                if (current != btnPlay && current != btnRew && current != btnFwd &&
                    current != btnScale && current != btnQuality && current != btnFullscreen &&
                    current != customSeekbar
                ) {
                    btnPlay?.requestFocus()
                }
            } else if (activity.currentFocus == null) {
                onFallbackTvFocus?.invoke() ?: btnPlay?.requestFocus()
            }
        }
    }

    fun showInfo(text: String) {
        infoText?.text = text
        infoText?.visibility = View.VISIBLE
        infoText?.bringToFront()
        handler.removeCallbacks(hideInfoRunnable)
        handler.postDelayed(hideInfoRunnable, 1500)
    }

    fun showChannelNameOverlay(name: String) {
        channelNameOverlay?.text = name
        channelNameOverlay?.visibility = View.VISIBLE
        channelNameOverlay?.bringToFront()
        handler.removeCallbacks(hideChannelNameRunnable)
        handler.postDelayed(hideChannelNameRunnable, 1000)
    }

    fun updatePlayButtonIcon(active: Boolean) {
        btnPlay?.text = if (active) "||" else "▶"
    }

    fun syncFullscreenButtonText(isFullscreen: Boolean) {
        btnFullscreen?.post {
            if (controlsContainer?.visibility == View.VISIBLE) {
                btnFullscreen?.visibility = View.VISIBLE
                btnFullscreen?.alpha = 1.0f
            }
            btnFullscreen?.text = if (isFullscreen) "X" else "[ ]"
            btnFullscreen?.requestLayout()
        }
    }

    fun hideOverlaysForPip() {
        controlsContainer?.visibility = View.GONE
        epgStripLayout?.visibility = View.GONE
        infoText?.visibility = View.GONE
        channelNameOverlay?.visibility = View.GONE
    }

    fun updateEpgStrip(channel: Channel?, catchupProgram: EpgProgram? = catchupProgramProvider()) {
        if (channel == null || (!isFullscreenProvider() && !TvManager.isTvMode)) {
            epgStripLayout?.visibility = View.GONE
            return
        }

        val assignedNumber = channelNumberProvider(channel)
        epgChannelName?.text = ChannelNumberStore.buildStyledChannelTitle(channel.name, assignedNumber)

        val logoUrl = channel.logoUrl
        if (!logoUrl.isNullOrEmpty()) {
            if (!lastStripLogoLoaded || lastStripLogoUrl != logoUrl) {
                lastStripLogoUrl = logoUrl
                lastStripLogoLoaded = true
                epgChannelLogo?.let {
                    Glide.with(activity)
                        .load(logoUrl)
                        .apply(
                            RequestOptions()
                                .placeholder(android.R.drawable.ic_menu_gallery)
                                .error(android.R.drawable.ic_menu_gallery)
                                .override(100, 100)
                        )
                        .into(it)
                }
            }
        } else if (lastStripLogoUrl != null || !lastStripLogoLoaded) {
            lastStripLogoUrl = null
            lastStripLogoLoaded = true
            epgChannelLogo?.setImageResource(android.R.drawable.ic_menu_gallery)
        }

        if (catchupProgram != null) {
            hasCachedLiveStrip = false
            epgStripLayout?.visibility = View.VISIBLE
            epgCurrentProgress?.visibility = View.VISIBLE
            val startStr = osdTimeFormat.format(Date(catchupProgram.startMs))
            val endStr = if (catchupProgram.endMs > 0L) osdTimeFormat.format(Date(catchupProgram.endMs)) else ""
            epgCurrentTime?.text = if (endStr.isNotEmpty()) "$startStr - $endStr" else startStr
            epgCurrentTitle?.text = "↺ ${catchupProgram.title}"

            val p = playerProvider()
            val dur = p?.duration ?: C.TIME_UNSET
            val pos = p?.currentPosition ?: 0L
            if (dur > 0L && dur != C.TIME_UNSET) {
                epgCurrentProgress?.progress = ((pos.toFloat() / dur.toFloat()) * 100f).toInt().coerceIn(0, 100)
            } else {
                epgCurrentProgress?.progress = 0
            }
            epgNextTime?.text = ""
            epgNextTitle?.text = "Catchup • Tap LIVE to return"
            return
        }

        val channelKey = "${channel.tvgId.orEmpty()}|${channel.name}|${channel.url}"
        val now = System.currentTimeMillis()
        val epgLoadedNow = EpgManager.isEpgLoaded
        val cachedCurrent = lastStripCurrentShow
        val cachedNext = lastStripNextShow
        val cacheValid = hasCachedLiveStrip &&
            lastStripChannelKey == channelKey &&
            lastStripEpgLoaded == epgLoadedNow &&
            (cachedCurrent == null || now < cachedCurrent.endMs) &&
            (cachedCurrent != null || cachedNext == null || now < cachedNext.startMs)

        val currentShow: EpgProgram?
        val nextShow: EpgProgram?
        if (cacheValid) {
            currentShow = cachedCurrent
            nextShow = cachedNext
        } else {
            val resolved = EpgManager.getCurrentAndNextProgram(channel.tvgId, channel.name)
            currentShow = resolved.first
            nextShow = resolved.second
            lastStripChannelKey = channelKey
            lastStripCurrentShow = currentShow
            lastStripNextShow = nextShow
            lastStripEpgLoaded = epgLoadedNow
            hasCachedLiveStrip = true

            if (currentShow != null) {
                epgStripLayout?.visibility = View.VISIBLE
                epgCurrentProgress?.visibility = View.VISIBLE
                val startStr = osdTimeFormat.format(Date(currentShow.startMs))
                val endStr = osdTimeFormat.format(Date(currentShow.endMs))
                epgCurrentTime?.text = "$startStr - $endStr"
                epgCurrentTitle?.text = currentShow.title

                if (nextShow != null) {
                    val nextStartStr = osdTimeFormat.format(Date(nextShow.startMs))
                    val nextEndStr = osdTimeFormat.format(Date(nextShow.endMs))
                    epgNextTime?.text = "$nextStartStr - $nextEndStr"
                    epgNextTitle?.text = nextShow.title
                } else {
                    epgNextTime?.text = ""
                    epgNextTitle?.text = "No upcoming show"
                }
            } else {
                epgStripLayout?.visibility = View.VISIBLE
                epgCurrentTitle?.text = "No EPG teleguide"
                epgCurrentTime?.text = ""
                epgCurrentProgress?.progress = 0
                epgCurrentProgress?.visibility = View.GONE
                epgNextTime?.text = ""
                epgNextTitle?.text = "No upcoming show"
            }
        }

        if (currentShow != null) {
            epgStripLayout?.visibility = View.VISIBLE
            epgCurrentProgress?.visibility = View.VISIBLE
            val totalDuration = currentShow.endMs - currentShow.startMs
            val elapsed = now - currentShow.startMs
            if (totalDuration > 0 && elapsed > 0) {
                epgCurrentProgress?.progress =
                    ((elapsed.toFloat() / totalDuration.toFloat()) * 100).toInt()
            } else {
                epgCurrentProgress?.progress = 0
            }
        } else {
            epgStripLayout?.visibility = View.VISIBLE
            epgCurrentTitle?.text = "No EPG teleguide"
            epgCurrentTime?.text = ""
            epgCurrentProgress?.progress = 0
            epgCurrentProgress?.visibility = View.GONE
        }
    }

    fun clearCallbacks() {
        updateSeekRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(hideControlsRunnable)
        handler.removeCallbacks(hideInfoRunnable)
        handler.removeCallbacks(hideChannelNameRunnable)
    }

    private fun formatTime(ms: Long): String {
        val totalSecs = (ms / 1000).toInt()
        val secs = totalSecs % 60
        val mins = (totalSecs / 60) % 60
        val hrs = totalSecs / 3600
        return if (hrs > 0) {
            String.format("%02d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format("%02d:%02d", mins, secs)
        }
    }
}
