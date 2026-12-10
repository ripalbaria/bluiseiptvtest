package com.bluise.iptv.ui

import android.content.Context
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.Display
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.bluise.iptv.TvManager
import com.bluise.iptv.core.CatchupUrlBuilder
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.EpgProgram
import com.bluise.iptv.core.PlayerEngine

/**
 * Owns ExoPlayer lifecycle, channel playback, track quality lock,
 * error retries, background pause/resume, resize mode, and first-frame haptics.
 */
@OptIn(UnstableApi::class)
class PlaybackController(
    private val activity: AppCompatActivity,
    private val handler: Handler,
    private val playerViewProvider: () -> PlayerView?,
    private val channelsProvider: () -> List<Channel>,
    private val allChannelsProvider: () -> List<Channel>,
    private val onPlayStateChanged: (isActive: Boolean) -> Unit,
    private val onBitrateUpdated: (info: String) -> Unit,
    private val onBeforeChannelStart: (channel: Channel) -> Unit,
    private val onAfterChannelStart: (channel: Channel) -> Unit,
    private val onScrollChannelIntoView: (index: Int) -> Unit
) {

    companion object {
        private const val TAG = "PlaybackController"
        internal const val VIDEO_MODE_AUTO = 0
        internal const val VIDEO_MODE_DATA_SAVER = 1
        internal const val VIDEO_MODE_HIGH = 2

        internal fun shouldSyncVideoQuality(lastAppliedMode: Int, currentMode: Int): Boolean =
            lastAppliedMode != currentMode

        internal fun selectBestVideoTrackCandidate(
            candidates: List<VideoTrackCandidate>,
            videoMode: Int
        ): VideoTrackCandidate? {
            if (videoMode != VIDEO_MODE_DATA_SAVER && videoMode != VIDEO_MODE_HIGH) return null
            if (candidates.isEmpty()) return null

            val supported = candidates.filter { it.isSupported }
            val pool = if (supported.isNotEmpty()) supported else candidates

            val withBitrate = pool.filter { it.bitrate > 0 }
            val candidatesToCompare = if (withBitrate.isNotEmpty()) {
                withBitrate
            } else {
                pool.filter { it.width > 0 && it.height > 0 }
            }
            if (candidatesToCompare.isEmpty()) return pool.firstOrNull()

            val comparator = compareBy<VideoTrackCandidate>(
                { if (withBitrate.isNotEmpty()) it.bitrate else 0 },
                { it.width.toLong() * it.height.toLong() }
            )
            return if (videoMode == VIDEO_MODE_DATA_SAVER) {
                candidatesToCompare.minWithOrNull(comparator)
            } else {
                candidatesToCompare.maxWithOrNull(comparator)
            }
        }

        internal fun selectBestDisplayModeId(
            videoFrameRate: Float,
            currentMode: DisplayModeCandidate,
            supportedModes: List<DisplayModeCandidate>
        ): Int? {
            if (videoFrameRate <= 1f) return null

            val sameResolution = supportedModes.filter {
                it.physicalWidth == currentMode.physicalWidth &&
                    it.physicalHeight == currentMode.physicalHeight
            }
            if (sameResolution.size <= 1) return null

            data class ScoredMode(
                val modeId: Int,
                val deltaPerFrame: Float,
                val multiplier: Int,
                val isCurrentMode: Boolean
            )

            val matches = sameResolution.mapNotNull { candidate ->
                var bestMatch: ScoredMode? = null
                for (multiplier in 1..5) {
                    val delta = kotlin.math.abs((candidate.refreshRate / multiplier) - videoFrameRate)
                    if (delta <= 0.1f) {
                        val scored = ScoredMode(
                            modeId = candidate.modeId,
                            deltaPerFrame = delta,
                            multiplier = multiplier,
                            isCurrentMode = candidate.modeId == currentMode.modeId
                        )
                        if (bestMatch == null ||
                            scored.deltaPerFrame + 0.0001f < bestMatch.deltaPerFrame ||
                            (kotlin.math.abs(scored.deltaPerFrame - bestMatch.deltaPerFrame) <= 0.005f &&
                                scored.multiplier < bestMatch.multiplier)
                        ) {
                            bestMatch = scored
                        }
                    }
                }
                bestMatch
            }

            if (matches.isEmpty()) return null

            val best = matches.minWithOrNull(
                Comparator { a, b ->
                    when {
                        kotlin.math.abs(a.deltaPerFrame - b.deltaPerFrame) > 0.005f ->
                            a.deltaPerFrame.compareTo(b.deltaPerFrame)
                        a.multiplier != b.multiplier ->
                            a.multiplier.compareTo(b.multiplier)
                        a.isCurrentMode != b.isCurrentMode ->
                            if (a.isCurrentMode) -1 else 1
                        else -> a.modeId.compareTo(b.modeId)
                    }
                }
            )
            return best?.modeId
        }

        private val STANDARD_FRAME_RATES = floatArrayOf(
            23.976f, 24.0f, 25.0f, 29.97f, 30.0f, 48.0f, 50.0f, 59.94f, 60.0f, 120.0f
        )

        internal fun snapStandardFrameRate(rawFps: Float): Float {
            if (rawFps <= 1f) return Format.NO_VALUE.toFloat()
            var bestRate = rawFps
            var bestDiff = Float.MAX_VALUE
            for (standard in STANDARD_FRAME_RATES) {
                val diff = kotlin.math.abs(standard - rawFps)
                if (diff <= 0.35f && diff < bestDiff) {
                    bestDiff = diff
                    bestRate = standard
                }
            }
            return bestRate
        }

        internal fun formatRateForHud(rate: Float): String {
            val rounded = kotlin.math.round(rate)
            return if (kotlin.math.abs(rate - rounded) < 0.015f) {
                rounded.toInt().toString()
            } else {
                String.format(java.util.Locale.US, "%.2f", rate)
            }
        }
    }

    var player: ExoPlayer? = null
        private set
    var currentPlayingChannel: Channel? = null
        private set
    var activeCatchupProgram: EpgProgram? = null
        private set
    var isStartOverSession: Boolean = false
        private set
    var lastPlayedIndex: Int = -1
        private set
    var isManualTrackOverride: Boolean = false
    private var lastAppliedVideoMode: Int = -1
    var resizeMode: Int = AspectRatioFrameLayout.RESIZE_MODE_FIT
        private set

    private var autoRetryCount = 0
    private var lastErrorTime = 0L
    private var wasPausedByUser = false
    private var pausedOnStop = false
    private var pendingFirstFrameHaptic = false
    private var retryRunnable: Runnable? = null

    @Volatile
    private var detectedStreamFrameRate: Float = Format.NO_VALUE.toFloat()
    @Volatile
    private var lastMeasuredFormatKey: Int = 0
    private var lastFramePtsUs: Long = C.TIME_UNSET
    private var framePtsDeltaSumUs: Long = 0L
    private var framePtsSamples: Int = 0

    private val videoFrameMetadataListener = VideoFrameMetadataListener {
            presentationTimeUs,
            _,
            format,
            mediaFormat ->
        val formatKey = ((format.id?.hashCode() ?: 0) * 31 + format.width) * 31 + format.height
        if (formatKey != lastMeasuredFormatKey) {
            lastMeasuredFormatKey = formatKey
            detectedStreamFrameRate = Format.NO_VALUE.toFloat()
            lastFramePtsUs = C.TIME_UNSET
            framePtsDeltaSumUs = 0L
            framePtsSamples = 0
        }
        if (detectedStreamFrameRate > 1f) return@VideoFrameMetadataListener

        var resolved = if (format.frameRate > 1f) {
            snapStandardFrameRate(format.frameRate)
        } else {
            mediaFormat?.let { extractMediaFormatFrameRate(it) }?.let { snapStandardFrameRate(it) }
                ?: Format.NO_VALUE.toFloat()
        }

        if (resolved <= 1f) {
            val prevPts = lastFramePtsUs
            lastFramePtsUs = presentationTimeUs
            if (prevPts != C.TIME_UNSET) {
                val deltaUs = presentationTimeUs - prevPts
                if (deltaUs in 5_000L..120_000L) {
                    framePtsDeltaSumUs += deltaUs
                    framePtsSamples++
                    if (framePtsSamples >= 12) {
                        val avgFps = (framePtsSamples.toFloat() * 1_000_000f) / framePtsDeltaSumUs.toFloat()
                        resolved = snapStandardFrameRate(avgFps)
                    }
                }
            }
        }

        if (resolved > 1f) {
            detectedStreamFrameRate = resolved
            handler.post {
                val activePlayer = player ?: return@post
                if (PlayerEngine.isMatchFrameRateEnabled(activity)) {
                    applyDisplayRefreshRate(activePlayer)
                    emitDebugHud(activePlayer)
                }
            }
        }
    }

    fun isPlaybackActive(): Boolean {
        val p = player
        return p != null && (p.isPlaying || p.playWhenReady)
    }

    fun isUiPlayButtonActive(): Boolean {
        val p = player
        return p != null && (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING))
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
    }

    fun cycleResizeMode() {
        val view = playerViewProvider() ?: return
        resizeMode = when (resizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        view.resizeMode = resizeMode
    }

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying || p.playWhenReady) {
            wasPausedByUser = true
            p.pause()
        } else {
            wasPausedByUser = false
            if (p.playbackState == Player.STATE_IDLE) {
                p.prepare()
            }
            p.play()
        }
        onPlayStateChanged(isUiPlayButtonActive())
    }

    fun pauseForBackground() {
        clearPreferredDisplayMode()
        val p = player ?: return
        if (p.playWhenReady || p.isPlaying) {
            pausedOnStop = true
            p.pause()
            onPlayStateChanged(isUiPlayButtonActive())
        }
    }

    fun resumeFromBackgroundIfNeeded() {
        if (pausedOnStop && !wasPausedByUser) {
            pausedOnStop = false
            player?.let { p ->
                if (p.playbackState == Player.STATE_IDLE) {
                    p.prepare()
                }
                p.play()
                onPlayStateChanged(isUiPlayButtonActive())
            }
        }
    }

    fun syncFrameRateMatchingFromPrefs() {
        val activePlayer = player ?: return
        val enabled = PlayerEngine.isMatchFrameRateEnabled(activity)
        applyFrameRateStrategy(activePlayer, enabled)
        if (enabled) {
            applyDisplayRefreshRate(activePlayer)
        } else {
            clearPreferredDisplayMode()
        }
        emitDebugHud(activePlayer)
    }

    private fun applyFrameRateStrategy(activePlayer: ExoPlayer, matchFrameRateEnabled: Boolean) {
        activePlayer.setVideoChangeFrameRateStrategy(
            if (matchFrameRateEnabled) {
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            } else {
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            }
        )
    }

    private fun readDisplayModesSnapshot(): Pair<DisplayModeCandidate, List<DisplayModeCandidate>>? {
        val display = currentActivityDisplay() ?: return null
        val toCandidate: (Display.Mode) -> DisplayModeCandidate = { m ->
            DisplayModeCandidate(
                modeId = m.modeId,
                physicalWidth = m.physicalWidth,
                physicalHeight = m.physicalHeight,
                refreshRate = m.refreshRate
            )
        }
        return toCandidate(display.mode) to display.supportedModes.map(toCandidate)
    }

    private fun applyDisplayRefreshRate(activePlayer: ExoPlayer) {
        if (!PlayerEngine.isMatchFrameRateEnabled(activity) || activity.isInPictureInPictureMode) {
            clearPreferredDisplayMode()
            return
        }

        val frameRate = resolveActiveVideoFrameRate(activePlayer)
        if (frameRate <= 1f) return

        val (currentCandidate, supported) = readDisplayModesSnapshot() ?: return
        val bestModeId = selectBestDisplayModeId(frameRate, currentCandidate, supported) ?: return
        setWindowPreferredDisplayModeId(bestModeId, currentCandidate.modeId)
    }

    private fun resolveActiveVideoFrameRate(activePlayer: ExoPlayer): Float {
        val directRate = activePlayer.videoFormat?.frameRate ?: Format.NO_VALUE.toFloat()
        if (directRate > 1f) return snapStandardFrameRate(directRate)

        for (group in activePlayer.currentTracks.groups) {
            if (group.type == C.TRACK_TYPE_VIDEO) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        val rate = group.getTrackFormat(i).frameRate
                        if (rate > 1f) return snapStandardFrameRate(rate)
                    }
                }
            }
        }
        val measured = detectedStreamFrameRate
        return if (measured > 1f) measured else Format.NO_VALUE.toFloat()
    }

    private fun extractMediaFormatFrameRate(mediaFormat: MediaFormat): Float {
        if (!mediaFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) return Format.NO_VALUE.toFloat()
        val raw = runCatching { mediaFormat.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
            ?: runCatching { mediaFormat.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull()
            ?: return Format.NO_VALUE.toFloat()
        return if (raw > 1f) raw else Format.NO_VALUE.toFloat()
    }

    private fun resetFrameRateMeasurement() {
        detectedStreamFrameRate = Format.NO_VALUE.toFloat()
        lastMeasuredFormatKey = 0
        lastFramePtsUs = C.TIME_UNSET
        framePtsDeltaSumUs = 0L
        framePtsSamples = 0
    }

    private fun emitDebugHud(exoPlayer: ExoPlayer) {
        val format = exoPlayer.videoFormat ?: return
        var br = if (format.bitrate > 0) format.bitrate / 1000 else 0
        if (br == 0) {
            br = resolveBitrateFromTracks(exoPlayer, format.id, format.width, format.height)
        }
        val base = "${format.width}x${format.height} | ${br}kbps"
        if (!PlayerEngine.isMatchFrameRateEnabled(activity)) {
            onBitrateUpdated(base)
            return
        }
        val fps = resolveActiveVideoFrameRate(exoPlayer)
        onBitrateUpdated("$base | ${buildDisplayRefreshSummary(fps)}")
    }

    private fun buildDisplayRefreshSummary(fps: Float): String {
        val fpsText = if (fps > 1f) "${formatRateForHud(fps)}fps" else "...fps"
        val (currentCandidate, supported) = readDisplayModesSnapshot() ?: return fpsText
        val sameResModes = supported.filter {
            it.physicalWidth == currentCandidate.physicalWidth &&
                it.physicalHeight == currentCandidate.physicalHeight
        }
        val availHz = sameResModes
            .map { formatRateForHud(it.refreshRate) }
            .distinct()
            .joinToString("/")
        if (sameResModes.size <= 1) {
            return "$fpsText [TV:${formatRateForHud(currentCandidate.refreshRate)}Hz only]"
        }
        val targetId = if (fps > 1f) selectBestDisplayModeId(fps, currentCandidate, supported) else null
        val targetRate = targetId?.let { id -> sameResModes.firstOrNull { it.modeId == id }?.refreshRate }
        return if (targetRate != null) {
            "$fpsText -> ${formatRateForHud(targetRate)}Hz (Modes:$availHz)"
        } else {
            "$fpsText [TV:${formatRateForHud(currentCandidate.refreshRate)}Hz, Modes:$availHz]"
        }
    }

    private fun currentActivityDisplay(): Display? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        }
    }

    private fun setWindowPreferredDisplayModeId(targetModeId: Int, currentDisplayModeId: Int) {
        val window = activity.window ?: return
        val params = window.attributes
        val desiredModeId = if (targetModeId == currentDisplayModeId && params.preferredDisplayModeId == 0) {
            0
        } else {
            targetModeId
        }
        if (params.preferredDisplayModeId != desiredModeId) {
            params.preferredDisplayModeId = desiredModeId
            window.attributes = params
        }
    }

    private fun clearPreferredDisplayMode() {
        val window = activity.window ?: return
        val params = window.attributes
        if (params.preferredDisplayModeId != 0) {
            params.preferredDisplayModeId = 0
            window.attributes = params
        }
    }

    fun syncVideoQualityFromPrefs() {
        val activePlayer = player ?: return
        val videoMode = readVideoMode()
        if (!shouldSyncVideoQuality(lastAppliedVideoMode, videoMode)) return

        lastAppliedVideoMode = videoMode
        isManualTrackOverride = false
        applyVideoModeParameters(activePlayer, videoMode)
        lockConfiguredVideoTrackIfNeeded(activePlayer, activePlayer.currentTracks, videoMode)
    }

    private fun readVideoMode(): Int =
        activity.getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)
            .getInt("video_mode", VIDEO_MODE_AUTO)

    private fun applyVideoModeParameters(activePlayer: ExoPlayer, videoMode: Int) {
        val selector = activePlayer.trackSelector as? DefaultTrackSelector
        val trackBuilder = selector?.buildUponParameters()
            ?: activePlayer.trackSelectionParameters.buildUpon()
        trackBuilder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        trackBuilder.setPreferredAudioLanguages("hi", "en")
        trackBuilder.setForceLowestBitrate(videoMode == VIDEO_MODE_DATA_SAVER)
        trackBuilder.setForceHighestSupportedBitrate(videoMode == VIDEO_MODE_HIGH)
        if (videoMode == VIDEO_MODE_HIGH) {
            trackBuilder.clearViewportSizeConstraints()
        } else if (trackBuilder is DefaultTrackSelector.Parameters.Builder) {
            trackBuilder.setViewportSizeToPhysicalDisplaySize(activity, true)
        }
        activePlayer.trackSelectionParameters = trackBuilder.build()
    }

    private fun lockConfiguredVideoTrackIfNeeded(
        activePlayer: ExoPlayer,
        tracks: Tracks,
        videoMode: Int
    ) {
        if (videoMode != VIDEO_MODE_DATA_SAVER && videoMode != VIDEO_MODE_HIGH) return

        val candidates = ArrayList<VideoTrackCandidate>()
        for (i in 0 until tracks.groups.size) {
            val group = tracks.groups[i]
            if (group.type == C.TRACK_TYPE_VIDEO) {
                for (j in 0 until group.length) {
                    val format = group.getTrackFormat(j)
                    candidates.add(
                        VideoTrackCandidate(
                            groupIndex = i,
                            trackIndex = j,
                            bitrate = format.bitrate,
                            width = format.width,
                            height = format.height,
                            isSupported = group.isTrackSupported(j)
                        )
                    )
                }
            }
        }

        val target = selectBestVideoTrackCandidate(candidates, videoMode) ?: return
        val targetTracksGroup = tracks.groups[target.groupIndex]
        if (targetTracksGroup.isTrackSelected(target.trackIndex)) {
            return
        }

        val targetGroup = targetTracksGroup.mediaTrackGroup
        val currentParams = activePlayer.trackSelectionParameters
        val overrideConfig = currentParams.overrides[targetGroup]
        val isAlreadyLocked = overrideConfig != null &&
            overrideConfig.trackIndices.size == 1 &&
            overrideConfig.trackIndices.contains(target.trackIndex) &&
            currentParams.overrides.keys.count { it.type == C.TRACK_TYPE_VIDEO } == 1

        if (!isAlreadyLocked) {
            val builder = currentParams.buildUpon()
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            builder.setOverrideForType(TrackSelectionOverride(targetGroup, target.trackIndex))
            activePlayer.trackSelectionParameters = builder.build()
        }
    }

    fun playChannel(channel: Channel) {
        playChannelInternal(
            playbackChannel = channel,
            syncChannel = channel,
            catchupProgram = null,
            isStartOver = false,
            forceStaticVod = false
        )
    }

    fun playCatchupProgram(
        baseChannel: Channel,
        program: EpgProgram,
        isStartOver: Boolean = false
    ): Boolean {
        val request = CatchupUrlBuilder.buildCatchupRequest(
            baseChannel = baseChannel,
            program = program,
            isStartOver = isStartOver
        ) ?: run {
            Toast.makeText(activity, "Catchup unavailable for this channel", Toast.LENGTH_SHORT).show()
            return false
        }
        playChannelInternal(
            playbackChannel = request.playbackChannel,
            syncChannel = baseChannel,
            catchupProgram = program,
            isStartOver = isStartOver,
            forceStaticVod = true
        )
        return true
    }

    fun returnToLiveChannel(): Boolean {
        val base = currentPlayingChannel ?: return false
        playChannel(base)
        return true
    }

    fun startOverCurrentLiveProgram(): Boolean {
        val base = currentPlayingChannel ?: return false
        if (!base.hasCatchupSupport()) return false
        val liveProg = EpgManager.getCurrentProgram(base.tvgId, base.name) ?: run {
            Toast.makeText(activity, "No live EPG program to restart", Toast.LENGTH_SHORT).show()
            return false
        }
        return playCatchupProgram(base, liveProg, isStartOver = true)
    }

    private fun resetChannelSessionState(
        syncChannel: Channel,
        catchupProgram: EpgProgram?,
        isStartOver: Boolean
    ) {
        isManualTrackOverride = false
        resetFrameRateMeasurement()
        wasPausedByUser = false
        pausedOnStop = false
        pendingFirstFrameHaptic = true
        lastErrorTime = 0L
        autoRetryCount = 0

        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null

        currentPlayingChannel = syncChannel
        activeCatchupProgram = catchupProgram
        isStartOverSession = isStartOver
        lastPlayedIndex = allChannelsProvider().indexOf(syncChannel)
    }

    private fun startPlaybackForChannel(
        playbackChannel: Channel,
        syncChannel: Channel,
        forceStaticVod: Boolean
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        try {
            if (player == null) {
                val created = PlayerEngine.createPlayer(activity)
                player = created
                val view = playerViewProvider()
                view?.player = created
                view?.controllerAutoShow = false
                created.addListener(createPlayerListener())
                created.setVideoFrameMetadataListener(videoFrameMetadataListener)
            }

            val videoMode = readVideoMode()
            lastAppliedVideoMode = videoMode
            applyVideoModeParameters(player!!, videoMode)
            applyFrameRateStrategy(player!!, PlayerEngine.isMatchFrameRateEnabled(activity))

            PlayerEngine.playChannel(
                context = activity,
                player = player!!,
                channel = playbackChannel,
                forceStaticVod = forceStaticVod,
                syncChannel = syncChannel
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play channel (${PlayerEngine.sanitizeUrlForLog(playbackChannel.url)})", e)
        }
    }

    private fun playChannelInternal(
        playbackChannel: Channel,
        syncChannel: Channel,
        catchupProgram: EpgProgram?,
        isStartOver: Boolean,
        forceStaticVod: Boolean
    ) {
        if (playbackChannel.url.isEmpty()) return
        resetChannelSessionState(syncChannel, catchupProgram, isStartOver)
        onBeforeChannelStart(syncChannel)
        startPlaybackForChannel(playbackChannel, syncChannel, forceStaticVod)
        onAfterChannelStart(syncChannel)
    }

    fun playNextChannel() {
        zapByOffset(1)
    }

    fun playPreviousChannel() {
        zapByOffset(-1)
    }

    private fun zapByOffset(delta: Int) {
        val list = channelsProvider()
        if (list.isEmpty()) return
        val currentIndex = resolveCurrentChannelIndex(list)
        val targetIndex = if (delta > 0) {
            if (currentIndex != -1 && currentIndex < list.size - 1) currentIndex + 1 else 0
        } else {
            if (currentIndex > 0) currentIndex - 1 else list.size - 1
        }
        playChannel(list[targetIndex])
        onScrollChannelIntoView(targetIndex)
    }

    fun release() {
        clearPreferredDisplayMode()
        resetFrameRateMeasurement()
        wasPausedByUser = false
        pausedOnStop = false
        pendingFirstFrameHaptic = false
        activeCatchupProgram = null
        isStartOverSession = false

        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null

        player?.clearVideoFrameMetadataListener(videoFrameMetadataListener)
        player?.release()
        player = null
        PlayerEngine.release()
    }

    private fun resolveCurrentChannelIndex(list: List<Channel>): Int {
        val idx = list.indexOf(currentPlayingChannel)
        if (idx != -1) return idx
        val currentUrl = player?.currentMediaItem?.localConfiguration?.uri?.toString() ?: ""
        return list.indexOfFirst { it.url == currentUrl }
    }

    private fun createPlayerListener(): Player.Listener {
        return object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                onPlayStateChanged(isUiPlayButtonActive())
                playerViewProvider()?.keepScreenOn = isPlaying
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                onPlayStateChanged(isUiPlayButtonActive())
            }

            override fun onRenderedFirstFrame() {
                if (pendingFirstFrameHaptic) {
                    pendingFirstFrameHaptic = false
                    triggerFirstFrameHaptic()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val view = playerViewProvider()
                view?.post {
                    view.findViewById<TextView>(androidx.media3.ui.R.id.exo_error_message)
                        ?.visibility = View.GONE
                }
                val errorDetail = error.cause?.message ?: error.errorCodeName
                val maxRetries = 3

                if (autoRetryCount < maxRetries) {
                    autoRetryCount++
                    Toast.makeText(
                        activity,
                        "Network drop... Retrying ($autoRetryCount/$maxRetries)",
                        Toast.LENGTH_SHORT
                    ).show()
                    retryRunnable = Runnable {
                        if (player != null && !wasPausedByUser) {
                            player?.prepare()
                            player?.playWhenReady = true
                        }
                        retryRunnable = null
                    }
                    handler.postDelayed(retryRunnable!!, 2000)
                } else {
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastErrorTime > 10000) {
                        lastErrorTime = currentTime
                        Toast.makeText(
                            activity,
                            "Stream Offline: $errorDetail",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }

            override fun onEvents(eventPlayer: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_VIDEO_SIZE_CHANGED) ||
                    events.contains(Player.EVENT_TRACKS_CHANGED)
                ) {
                    val exoPlayer = eventPlayer as? ExoPlayer ?: return
                    if (exoPlayer.videoFormat == null) return
                    applyDisplayRefreshRate(exoPlayer)
                    emitDebugHud(exoPlayer)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (isManualTrackOverride) return
                val activePlayer = player ?: return
                lockConfiguredVideoTrackIfNeeded(activePlayer, tracks, readVideoMode())
            }
        }
    }

    private fun resolveBitrateFromTracks(
        eventPlayer: Player,
        formatId: String?,
        width: Int,
        height: Int
    ): Int {
        if (formatId != null) {
            for (group in eventPlayer.currentTracks.groups) {
                if (group.type == C.TRACK_TYPE_VIDEO) {
                    for (i in 0 until group.length) {
                        val tFormat = group.getTrackFormat(i)
                        if (tFormat.id == formatId && tFormat.bitrate > 0) {
                            return tFormat.bitrate / 1000
                        }
                    }
                }
            }
        }
        for (group in eventPlayer.currentTracks.groups) {
            if (group.type == C.TRACK_TYPE_VIDEO && group.isSelected) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        val tFormat = group.getTrackFormat(i)
                        if (tFormat.width == width && tFormat.height == height && tFormat.bitrate > 0) {
                            return tFormat.bitrate / 1000
                        }
                    }
                }
            }
        }
        return 0
    }

    private fun triggerFirstFrameHaptic() {
        if (TvManager.isTvMode) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vibrator.hasVibrator()) return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val amplitude = if (vibrator.hasAmplitudeControl()) 255 else VibrationEffect.DEFAULT_AMPLITUDE
                val effect = VibrationEffect.createOneShot(5L, amplitude)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val attrs = VibrationAttributes.Builder()
                        .setUsage(VibrationAttributes.USAGE_TOUCH)
                        .build()
                    vibrator.vibrate(effect, attrs)
                } else {
                    vibrator.vibrate(effect)
                }
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(5L)
            }
        }
    }

    internal data class DisplayModeCandidate(
        val modeId: Int,
        val physicalWidth: Int,
        val physicalHeight: Int,
        val refreshRate: Float
    )

    internal data class VideoTrackCandidate(
        val groupIndex: Int,
        val trackIndex: Int,
        val bitrate: Int,
        val width: Int,
        val height: Int,
        val isSupported: Boolean
    )
}
