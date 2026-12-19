package com.bluise.iptv

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.ChannelNumberStore
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.PlayerEngine
import com.bluise.iptv.ui.ChannelAdapter
import com.bluise.iptv.ui.GroupFolderAdapter
import com.bluise.iptv.ui.PipController
import com.bluise.iptv.ui.PlaybackController
import com.bluise.iptv.ui.PlayerGestureController
import com.bluise.iptv.ui.PlayerHudController
import com.bluise.iptv.ui.PlaylistCategoryController
import com.bluise.iptv.ui.RemoteNumberZapper
import com.bluise.iptv.ui.TrackSyncDialog
import com.bluise.iptv.ui.TvFocusLinearLayoutManager
import com.bluise.iptv.ui.VoiceSearchController
import java.util.IdentityHashMap
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val CHANNEL_LIST_HOLD_STEP_MS = 75L
    }

    private var flipper: ViewFlipper? = null
    private var playerView: PlayerView? = null
    private var playlistListView: ListView? = null
    private var channelListView: RecyclerView? = null
    private var overlayChannelListView: RecyclerView? = null
    private var btnSettings: Button? = null
    private var btnShowAll: Button? = null
    private var btnShowGroups: Button? = null
    private var searchContainer: LinearLayout? = null
    private var btnVoiceSearch: ImageButton? = null
    private var searchBar: EditText? = null

    private var playlistAdapter: ArrayAdapter<String>? = null
    private var channelAdapter: ChannelAdapter? = null
    private var overlayAdapter: ChannelAdapter? = null
    private var groupAdapter: GroupFolderAdapter? = null

    private val channels = ArrayList<Channel>()
    private val allChannels = ArrayList<Channel>()
    private val groupList = ArrayList<String>()
    private var isGroupView = false
    private var currentGroupFilter: String? = null
    private var currentCategory: String? = null

    private var isFullscreen = false
    private var isShowingFavorites = false
    private var isProcessing = false
    private var activePlaylistName: String? = null
    private var pendingJumpChannelNumber: Int? = null
    private val channelNumbersMap = LinkedHashMap<String, Int>()
    private var channelNumberListMode = false
    private var isNumberedFullscreenSession = false
    private var numberedEntryWasHomeScreen = false
    private var numberedEntryListFocusPos = -1
    private val numberedFullscreenChannels = ArrayList<Channel>()
    private val numberedChannelSources = IdentityHashMap<Channel, String>()
    private var overlayFocusListener: View.OnLayoutChangeListener? = null
    private var channelListFocusListener: View.OnLayoutChangeListener? = null
    private var isOverlayFocusPending = false
    private var lastChannelListHoldStepMs = 0L

    private lateinit var audioManager: AudioManager
    private lateinit var playlistController: PlaylistCategoryController
    private lateinit var hudController: PlayerHudController
    private lateinit var playbackController: PlaybackController
    private lateinit var pipController: PipController
    private var voiceSearchController: VoiceSearchController? = null
    private var remoteNumberZapper: RemoteNumberZapper? = null

    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            voiceSearchController?.onAudioPermissionResult(granted)
        }

    private val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private val executor = Executors.newFixedThreadPool(4)

    private val hideOverlayRunnable = Runnable {
        overlayChannelListView?.visibility = View.GONE
    }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                playlistController.dialogUrlInput?.setText(uri.toString())
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIndex != -1) {
                            var fileName = cursor.getString(nameIndex)
                            if (fileName.endsWith(".m3u", true)) {
                                fileName = fileName.substring(0, fileName.length - 4)
                            }
                            if (fileName.endsWith(".m3u8", true)) {
                                fileName = fileName.substring(0, fileName.length - 5)
                            }
                            playlistController.dialogNameInput?.setText(fileName)
                        }
                    }
                }
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        supportRequestWindowFeature(Window.FEATURE_NO_TITLE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        TvManager.checkMode(this)
        TvManager.applyOrientation(this)

        if (TvManager.isTvMode) {
            val layoutParams = window.attributes
            layoutParams.screenBrightness = 1.0f
            window.attributes = layoutParams
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        }

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        playlistController = PlaylistCategoryController(this, executor)
        hudController = PlayerHudController(this, handler)
        pipController = PipController(
            activity = this,
            handler = handler,
            isPlaybackActive = { playbackController.isPlaybackActive() },
            onTogglePlayPause = { playbackController.togglePlayPause() },
            onPauseForBackground = { playbackController.pauseForBackground() }
        )
        playbackController = PlaybackController(
            activity = this,
            handler = handler,
            playerViewProvider = { playerView },
            channelsProvider = {
                if (isNumberedFullscreenSession) numberedFullscreenChannels else channels
            },
            allChannelsProvider = {
                if (isNumberedFullscreenSession) numberedFullscreenChannels else allChannels
            },
            onPlayStateChanged = { isActive ->
                hudController.updatePlayButtonIcon(isActive)
                pipController.updatePipParamsIfInPip()
            },
            onBitrateUpdated = { info -> hudController.showDebugBitrate(info) },
            onBeforeChannelStart = {
                if (overlayChannelListView?.visibility == View.VISIBLE) {
                    hideOverlayList()
                }
                if (hudController.playerContainer?.visibility != View.VISIBLE) {
                    hudController.playerContainer?.visibility = View.VISIBLE
                }
                btnSettings?.visibility = View.GONE
                if (TvManager.isTvMode && !isFullscreen) {
                    toggleFullscreen()
                }
            },
            onAfterChannelStart = { ch ->
                hudController.ensureDebugTextAttached()
                showControls()
                val catchupProg = playbackController.activeCatchupProgram
                val overlayTitle = if (catchupProg != null) {
                    "${ch.name} • ↺ ${catchupProg.title}"
                } else {
                    ch.name
                }
                hudController.showChannelNameOverlay(overlayTitle)
            },
            onScrollChannelIntoView = { index ->
                if (!isFullscreen && channelListView?.visibility == View.VISIBLE) {
                    channelListView?.smoothScrollToPosition(index)
                }
            }
        )

        try {
            setContentView(R.layout.activity_main)
            supportActionBar?.hide()

            PlayerEngine.configureDohFromPrefs(this)
            PlayerEngine.prewarmUtcClock()
            playlistController.loadSavedState()
            channelNumbersMap.clear()
            channelNumbersMap.putAll(ChannelNumberStore.loadNumbers(this))

            setupUI()
            updatePlayerMargins(false)
            playlistAdapter?.notifyDataSetChanged()

            isProcessing = playlistController.playlists.isNotEmpty()
            playlistController.forceReloadAllPlaylists {
                isProcessing = false
                val pendingNum = pendingJumpChannelNumber
                if (pendingNum != null) {
                    pendingJumpChannelNumber = null
                    val match = ChannelNumberStore.findChannelAcrossPlaylists(
                        number = pendingNum,
                        orderedPlaylistNames = playlistController.getOrderedPlaylistNames(),
                        playlistChannelsMap = playlistController.playlistChannelsCache,
                        numbersMap = channelNumbersMap
                    )
                    if (match != null) {
                        playResolvedNumberedChannel(match.first, match.second)
                    } else {
                        Toast.makeText(
                            this@MainActivity,
                            "Channel $pendingNum not assigned",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else if (isShowingFavorites && currentCategory != null) {
                    openCategory(currentCategory!!)
                }
                if (TvManager.isTvMode &&
                    playlistController.playlists.isNotEmpty() &&
                    flipper?.displayedChild == 0
                ) {
                    playlistListView?.post { playlistListView?.requestFocus() }
                }
            }

            PlayerGestureController(
                activity = this,
                audioManager = audioManager,
                onShowInfo = { hudController.showInfo(it) },
                onSingleTap = {
                    if (overlayChannelListView?.visibility == View.VISIBLE) {
                        hideOverlayList()
                    } else if (hudController.isControlsVisible()) {
                        hudController.hideControls()
                    } else {
                        showControls()
                    }
                }
            ).attach(hudController.playerContainer)

            EpgManager.onEpgLoaded = {
                runOnUiThread {
                    refreshVisibleChannelRows(channelListView, channelAdapter)
                    refreshVisibleChannelRows(overlayChannelListView, overlayAdapter)
                    if (hudController.isControlsVisible()) {
                        hudController.updateEpgStrip(playbackController.currentPlayingChannel)
                    }
                }
            }

            EpgManager.fetchEpgInBackground(this)
            if (!TvManager.isTvMode) {
                pipController.register()
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Initialization failed", t)
            Toast.makeText(this, "Startup error: ${t.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun refreshVisibleChannelRows(
        rv: RecyclerView?,
        adapter: RecyclerView.Adapter<*>?
    ) {
        if (adapter == null) return
        if (rv == null || rv.visibility != View.VISIBLE || rv.adapter !== adapter) {
            adapter.notifyDataSetChanged()
            return
        }
        val lm = rv.layoutManager as? LinearLayoutManager
        val first = lm?.findFirstVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val last = lm?.findLastVisibleItemPosition() ?: RecyclerView.NO_POSITION
        val count = adapter.itemCount
        if (first != RecyclerView.NO_POSITION && last >= first && count > 0) {
            val start = (first - 2).coerceIn(0, count - 1)
            val end = (last + 2).coerceIn(start, count - 1)
            adapter.notifyItemRangeChanged(start, end - start + 1)
        } else {
            adapter.notifyDataSetChanged()
        }
    }

    override fun onStart() {
        super.onStart()
        pipController.cancelPendingDismissCheck()
        playbackController.resumeFromBackgroundIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        pipController.cancelPendingDismissCheck()
        playbackController.resumeFromBackgroundIfNeeded()
        playbackController.syncVideoQualityFromPrefs()
        PlayerEngine.configureDohFromPrefs(this)
        EpgManager.fetchEpgInBackground(this)
        refreshVisibleChannelRows(channelListView, channelAdapter)
        refreshVisibleChannelRows(overlayChannelListView, overlayAdapter)
    }

    override fun onStop() {
        super.onStop()
        voiceSearchController?.stopListening()
        remoteNumberZapper?.clear()
        pipController.cancelPendingDismissCheck()
        playbackController.pauseForBackground()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handledByNumberZapper = remoteNumberZapper?.handleDispatchKeyEvent(
            event = event,
            focusedView = currentFocus,
            isInPip = pipController.isInPictureInPictureMode(),
            hasTargetPlaylist = playlistController.hasAnyStreamPlaylist()
        ) ?: false
        if (handledByNumberZapper) return true

        if (!isFullscreen &&
            flipper?.displayedChild == 1 &&
            event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) &&
            channelListView?.hasFocus() == true
        ) {
            val now = SystemClock.uptimeMillis()
            if (event.repeatCount > 0 && now - lastChannelListHoldStepMs < CHANNEL_LIST_HOLD_STEP_MS) {
                return true
            }
            lastChannelListHoldStepMs = now
        }

        if (isFullscreen && event.action == KeyEvent.ACTION_DOWN) {
            val isControlsVisible = hudController.isControlsVisible()
            val isOverlayVisible = overlayChannelListView?.visibility == View.VISIBLE

            if (isOverlayVisible) {
                handler.removeCallbacks(hideOverlayRunnable)
                handler.postDelayed(hideOverlayRunnable, 7000)

                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE,
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        hideOverlayList()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (isOverlayFocusPending && event.repeatCount > 0) {
                            return true
                        }
                    }
                }
                return super.dispatchKeyEvent(event)
            }

            if (!isControlsVisible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        showOverlayList()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        playbackController.playPreviousChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        playbackController.playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        showControls()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                        playbackController.playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        playbackController.playPreviousChannel()
                        return true
                    }
                }
            } else {
                showControls()
                if (TvManager.isTvMode) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            return super.dispatchKeyEvent(event)
                        }
                    }
                }
                when (event.keyCode) {
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                        playbackController.playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        playbackController.playPreviousChannel()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showOverlayList() {
        hudController.hideControls()
        val activeList = if (isNumberedFullscreenSession) numberedFullscreenChannels else channels
        if (overlayChannelListView?.adapter != overlayAdapter) {
            overlayChannelListView?.adapter = overlayAdapter
        }
        overlayChannelListView?.visibility = View.VISIBLE

        if (activeList.isNotEmpty()) {
            val currentIndex = findChannelIndex(activeList, playbackController.currentPlayingChannel)
            isOverlayFocusPending = true
            focusRecyclerViewPosition(
                rv = overlayChannelListView,
                targetPos = currentIndex,
                scrollToTop = true,
                isOverlay = true
            )
        } else {
            isOverlayFocusPending = false
            overlayChannelListView?.requestFocus()
        }

        handler.removeCallbacks(hideOverlayRunnable)
        handler.postDelayed(hideOverlayRunnable, 7000)
    }

    private fun focusRecyclerViewPosition(
        rv: RecyclerView?,
        targetPos: Int,
        scrollToTop: Boolean,
        isOverlay: Boolean = false
    ) {
        if (rv == null) {
            if (isOverlay) isOverlayFocusPending = false
            return
        }
        val previousListener = if (isOverlay) overlayFocusListener else channelListFocusListener
        previousListener?.let { rv.removeOnLayoutChangeListener(it) }
        if (isOverlay) overlayFocusListener = null else channelListFocusListener = null

        val lm = rv.layoutManager as? LinearLayoutManager
        val itemCount = rv.adapter?.itemCount ?: 0
        if (lm == null || itemCount <= 0) {
            if (isOverlay) isOverlayFocusPending = false
            rv.requestFocus()
            return
        }

        val clampedPos = targetPos.coerceIn(0, itemCount - 1)
        fun scrollTargetIntoView() {
            if (scrollToTop) {
                lm.scrollToPositionWithOffset(clampedPos, 0)
            } else {
                lm.scrollToPosition(clampedPos)
            }
        }

        fun requestRowFocus(): Boolean {
            val row = lm.findViewByPosition(clampedPos) ?: return false
            if (isOverlay) isOverlayFocusPending = false
            return row.requestFocus()
        }

        fun postFocusWithRetry() {
            rv.post {
                if (!requestRowFocus()) {
                    scrollTargetIntoView()
                    rv.post {
                        requestRowFocus()
                        if (isOverlay) isOverlayFocusPending = false
                    }
                }
            }
        }

        rv.clearFocus()
        rv.stopScroll()
        if (scrollToTop || lm.findViewByPosition(clampedPos) == null) {
            scrollTargetIntoView()
        }

        if (!rv.isLayoutRequested && rv.isLaidOut && rv.visibility == View.VISIBLE) {
            postFocusWithRetry()
            return
        }

        lateinit var listener: View.OnLayoutChangeListener
        listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            rv.removeOnLayoutChangeListener(listener)
            if (isOverlay) {
                if (overlayFocusListener === listener) overlayFocusListener = null
            } else {
                if (channelListFocusListener === listener) channelListFocusListener = null
            }
            if (!rv.isComputingLayout && requestRowFocus()) return@OnLayoutChangeListener
            postFocusWithRetry()
        }
        if (isOverlay) overlayFocusListener = listener else channelListFocusListener = listener
        rv.addOnLayoutChangeListener(listener)
    }

    private fun findFocusedListPosition(rv: RecyclerView?): Int {
        val focused = rv?.focusedChild ?: return -1
        return (rv.layoutManager as? LinearLayoutManager)?.getPosition(focused) ?: -1
    }

    private fun findChannelIndex(list: List<Channel>, target: Channel?): Int {
        if (list.isEmpty() || target == null) return 0
        val byIdentity = list.indexOfFirst { it === target }
        if (byIdentity != -1) return byIdentity
        val byValue = list.indexOfFirst { it.url == target.url && it.name == target.name }
        return if (byValue != -1) byValue else 0
    }

    private fun hideOverlayList() {
        overlayFocusListener?.let { overlayChannelListView?.removeOnLayoutChangeListener(it) }
        overlayFocusListener = null
        isOverlayFocusPending = false
        overlayChannelListView?.clearFocus()
        overlayChannelListView?.stopScroll()
        overlayChannelListView?.visibility = View.GONE
        handler.removeCallbacks(hideOverlayRunnable)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (TvManager.isTvMode) return
        pipController.onUserLeaveHint(isChannelScreenVisible = flipper?.displayedChild == 1)
    }

    override fun onPictureInPictureModeChanged(
        isInPiP: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPiP, newConfig)
        pipController.handlePipModeChanged(
            isInPiP = isInPiP,
            newConfig = newConfig,
            onEnterPipUi = {
                hudController.hideOverlaysForPip()
                hideOverlayList()
                voiceSearchController?.stopListening()
                remoteNumberZapper?.clear()
                searchContainer?.visibility = View.GONE
                channelListView?.visibility = View.GONE
                playlistListView?.visibility = View.GONE
                findViewById<View>(R.id.groupFilterBar)?.visibility = View.GONE
                hudController.playerContainer?.layoutParams?.height =
                    ViewGroup.LayoutParams.MATCH_PARENT
                updatePlayerMargins(true)
                updateSettingsButtonVisibility()
            },
            onExitPipUi = {
                if (!isFullscreen) {
                    hudController.playerContainer?.layoutParams?.height =
                        (250 * resources.displayMetrics.density).toInt()
                    channelListView?.visibility = View.VISIBLE
                    searchContainer?.visibility = View.VISIBLE
                    if (currentCategory == null) {
                        findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE
                    }
                    playlistListView?.visibility = View.VISIBLE
                    updatePlayerMargins(false)
                    showSystemUI()
                    updateSettingsButtonVisibility()
                }
            },
            onShowControls = { showControls() }
        )
    }

    private fun updateSettingsButtonVisibility() {
        btnSettings?.visibility = when {
            pipController.isInPictureInPictureMode() -> View.GONE
            isFullscreen -> View.GONE
            flipper?.displayedChild == 1 -> View.GONE
            flipper?.displayedChild == 0 -> View.VISIBLE
            else -> View.GONE
        }
    }

    private fun hideSystemUI() {
        WindowCompat.getInsetsController(window, window.decorView).let { controller ->
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showSystemUI() {
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isFullscreen) hideSystemUI()
    }

    private fun setupUI() {
        flipper = findViewById(R.id.viewFlipper)
        playerView = findViewById(R.id.playerView)
        playlistListView = findViewById(R.id.playlistListView)
        channelListView = findViewById(R.id.channelListView)
        overlayChannelListView = findViewById(R.id.overlayChannelListView)
        btnShowAll = findViewById(R.id.btnShowAll)
        btnShowGroups = findViewById(R.id.btnShowGroups)
        searchContainer = findViewById(R.id.searchContainer)
        btnVoiceSearch = findViewById(R.id.btnVoiceSearch)
        searchBar = findViewById(R.id.searchBar)

        hudController.bind(
            playerView = playerView,
            playerProvider = { playbackController.player },
            channelProvider = { playbackController.currentPlayingChannel },
            channelNumberProvider = { ch ->
                ChannelNumberStore.getNumber(ch, channelNumbersMap, resolveChannelPlaylistName(ch))
            },
            catchupProgramProvider = { playbackController.activeCatchupProgram },
            isFullscreenProvider = { isFullscreen },
            onSeekTo = { playbackController.seekTo(it) },
            onToggleFullscreen = { toggleFullscreen() },
            onOpenTrackDialog = {
                TrackSyncDialog.show(
                    this,
                    playbackController.player,
                    playbackController.currentPlayingChannel,
                    TvManager.isTvMode
                ) { manual ->
                    playbackController.isManualTrackOverride = manual
                }
            },
            onTogglePlayPause = { playbackController.togglePlayPause() },
            onPrevChannel = { playbackController.playPreviousChannel() },
            onNextChannel = { playbackController.playNextChannel() },
            onCycleResizeMode = { playbackController.cycleResizeMode() },
            onBackPressed = { onBackPressedDispatcher.onBackPressed() },
            onCatchupActionClick = {
                if (playbackController.activeCatchupProgram != null) {
                    playbackController.returnToLiveChannel()
                } else {
                    playbackController.startOverCurrentLiveProgram()
                }
            }
        )

        channelListView?.layoutManager = TvFocusLinearLayoutManager(this)
        channelListView?.setHasFixedSize(true)
        channelListView?.setItemViewCacheSize(4)
        channelListView?.itemAnimator = null
        overlayChannelListView?.layoutManager = LinearLayoutManager(this)
        overlayChannelListView?.setHasFixedSize(true)
        overlayChannelListView?.itemAnimator = null

        val onChannelLongClick: (Channel) -> Unit = { ch ->
            val activeCat = currentCategory
            if (activeCat != null) {
                playlistController.showCategoryOptions(activeCat, ch) { openCategory(it) }
            } else {
                showPlaylistChannelOptions(ch)
            }
        }

        channelAdapter = ChannelAdapter(
            isTvMode = TvManager.isTvMode,
            onChannelClick = {
                exitNumberedFullscreenSession()
                playbackController.playChannel(it)
            },
            onChannelLongClick = onChannelLongClick,
            onCatchupProgramClick = { ch, prog ->
                exitNumberedFullscreenSession()
                playbackController.playCatchupProgram(ch, prog, isStartOver = false)
            },
            onLiveStartOverClick = { ch, prog ->
                exitNumberedFullscreenSession()
                if (playbackController.playCatchupProgram(ch, prog, isStartOver = true)) {
                    Toast.makeText(this, "↺ Starting '${prog.title}' from beginning", Toast.LENGTH_SHORT).show()
                }
            }
        )
        overlayAdapter = ChannelAdapter(
            isTvMode = TvManager.isTvMode,
            onChannelClick = { playbackController.playChannel(it) },
            onChannelLongClick = onChannelLongClick,
            onCatchupProgramClick = { ch, prog ->
                playbackController.playCatchupProgram(ch, prog, isStartOver = false)
            },
            onLiveStartOverClick = { ch, prog ->
                if (playbackController.playCatchupProgram(ch, prog, isStartOver = true)) {
                    Toast.makeText(this, "↺ Starting '${prog.title}' from beginning", Toast.LENGTH_SHORT).show()
                }
            },
            maxEpgCards = if (TvManager.isTvMode) 3 else 12
        )
        groupAdapter = GroupFolderAdapter(TvManager.isTvMode) { groupName ->
            loadGroupChannels(groupName)
        }

        channelListView?.adapter = channelAdapter
        overlayChannelListView?.adapter = overlayAdapter

        if (TvManager.isTvMode) {
            playlistListView?.isFocusable = true
            channelListView?.isFocusable = false
            channelListView?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            playlistListView?.itemsCanFocus = true
            overlayChannelListView?.isFocusable = false
            overlayChannelListView?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            btnShowAll?.isFocusable = true
            btnShowGroups?.isFocusable = true
        }

        btnSettings = Button(this).apply {
            text = "\u2699"
            textSize = 25f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }
        val btnParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            setMargins(0, 92, 30, 0)
        }
        findViewById<ViewGroup>(android.R.id.content).addView(btnSettings, btnParams)

        if (TvManager.isTvMode) {
            btnSettings?.isFocusable = true
            btnSettings?.setOnFocusChangeListener { v, hasFocus ->
                v.setBackgroundColor(if (hasFocus) Color.RED else Color.TRANSPARENT)
            }
        }

        val btnAdd = findViewById<Button>(R.id.btnAddPlaylist)
        val t1 = findViewById<Button>(R.id.tabMovie)
        val t2 = findViewById<Button>(R.id.tabEnt)
        val t3 = findViewById<Button>(R.id.tabInfo)
        val t4 = findViewById<Button>(R.id.tabNews)
        val t5 = findViewById<Button>(R.id.tabGuj)
        val t6 = findViewById<Button>(R.id.tabMusic)
        listOf(t1, t2, t3, t4, t5, t6).forEach { it.textSize = 12f }

        t1.setOnClickListener { openCategory("Movie") }
        t2.setOnClickListener { openCategory("Entertain") }
        t3.setOnClickListener { openCategory("Info") }
        t4.setOnClickListener { openCategory("News") }
        t5.setOnClickListener { openCategory("Gujarati") }
        t6.setOnClickListener { openCategory("Music") }

        TvManager.applyFocusEffect(
            t1, t2, t3, t4, t5, t6,
            hudController.btnBack!!, btnShowAll!!, btnShowGroups!!
        )

        setupPlaylistListView(btnAdd)
        setupSearchAndNavigation()
        setupVoiceSearch()
        setupRemoteNumberZapper()
    }

    private fun setupRemoteNumberZapper() {
        remoteNumberZapper = RemoteNumberZapper(
            activity = this,
            handler = handler,
            previewChannelNameProvider = { number ->
                ChannelNumberStore.findChannelAcrossPlaylists(
                    number = number,
                    orderedPlaylistNames = playlistController.getOrderedPlaylistNames(),
                    playlistChannelsMap = playlistController.playlistChannelsCache,
                    numbersMap = channelNumbersMap
                )?.second?.name
            },
            onCommitNumber = { number ->
                launchChannelByNumber(number)
            }
        )
    }

    private fun applyChannelNumberDisplayMode(enabled: Boolean) {
        channelNumberListMode = enabled
        updateAdapterNumberProviders()
    }

    private fun updateAdapterNumberProviders() {
        val listProvider: ((Channel) -> Int?)? = if (channelNumberListMode) {
            { ch ->
                val pl = activePlaylistName ?: playlistController.channelSourceMap[ch.url]
                ChannelNumberStore.getNumber(ch, channelNumbersMap, pl)
            }
        } else {
            null
        }
        val overlayProvider: ((Channel) -> Int?)? = if (isNumberedFullscreenSession) {
            { ch ->
                ChannelNumberStore.getNumber(ch, channelNumbersMap, resolveChannelPlaylistName(ch))
            }
        } else {
            listProvider
        }
        channelAdapter?.setChannelNumberProvider(listProvider)
        overlayAdapter?.setChannelNumberProvider(overlayProvider)
    }

    private fun resolveChannelPlaylistName(channel: Channel): String? {
        if (isNumberedFullscreenSession) {
            numberedChannelSources[channel]?.let { return it }
        }
        return activePlaylistName ?: playlistController.channelSourceMap[channel.url]
    }

    private fun buildPlaylistChannelsLookup(): Map<String, List<Channel>> {
        val cached = playlistController.playlistChannelsCache
        val currentPl = activePlaylistName
        if (currentPl.isNullOrBlank() || allChannels.isEmpty() || cached.containsKey(currentPl)) {
            return cached
        }
        return LinkedHashMap(cached).apply { put(currentPl, allChannels.toList()) }
    }

    private fun populateNumberedFullscreenLineup(
        fallbackPlaylistName: String,
        fallbackTarget: Channel
    ): Channel {
        val entries = ChannelNumberStore.collectAllNumberedChannels(
            orderedPlaylistNames = playlistController.getOrderedPlaylistNames(),
            playlistChannelsMap = buildPlaylistChannelsLookup(),
            numbersMap = channelNumbersMap
        )
        numberedFullscreenChannels.clear()
        numberedChannelSources.clear()

        var resolvedTarget = fallbackTarget
        if (entries.isNotEmpty()) {
            for (entry in entries) {
                numberedFullscreenChannels.add(entry.channel)
                numberedChannelSources[entry.channel] = entry.playlistName
                if (entry.channel === fallbackTarget ||
                    (entry.playlistName == fallbackPlaylistName &&
                        entry.channel.url == fallbackTarget.url &&
                        entry.channel.name == fallbackTarget.name)
                ) {
                    resolvedTarget = entry.channel
                }
            }
        } else {
            numberedFullscreenChannels.add(fallbackTarget)
            numberedChannelSources[fallbackTarget] = fallbackPlaylistName
        }
        return resolvedTarget
    }

    private fun exitNumberedFullscreenSession() {
        if (!isNumberedFullscreenSession) return
        isNumberedFullscreenSession = false
        numberedEntryWasHomeScreen = false
        numberedEntryListFocusPos = -1
        numberedFullscreenChannels.clear()
        numberedChannelSources.clear()
        updateAdapterNumberProviders()
        overlayAdapter?.submitList(channels)
    }

    private fun launchChannelByNumber(number: Int) {
        if (!playlistController.hasAnyStreamPlaylist()) {
            Toast.makeText(this, "No playlist added", Toast.LENGTH_SHORT).show()
            return
        }

        val cachedMatch = ChannelNumberStore.findChannelAcrossPlaylists(
            number = number,
            orderedPlaylistNames = playlistController.getOrderedPlaylistNames(),
            playlistChannelsMap = playlistController.playlistChannelsCache,
            numbersMap = channelNumbersMap
        )
        if (cachedMatch != null) {
            pendingJumpChannelNumber = null
            playResolvedNumberedChannel(cachedMatch.first, cachedMatch.second)
            return
        }

        val currentPl = activePlaylistName
        if (!currentPl.isNullOrBlank() && allChannels.isNotEmpty()) {
            val activeMatch = ChannelNumberStore.findChannelByNumber(
                number = number,
                channels = allChannels,
                numbersMap = channelNumbersMap,
                playlistName = currentPl
            )
            if (activeMatch != null) {
                pendingJumpChannelNumber = null
                playResolvedNumberedChannel(currentPl, activeMatch)
                return
            }
        }

        if (playlistController.isReloadingPlaylists()) {
            pendingJumpChannelNumber = number
            Toast.makeText(this, "Loading playlists...", Toast.LENGTH_SHORT).show()
            return
        }

        Toast.makeText(this, "Channel $number not assigned", Toast.LENGTH_SHORT).show()
    }

    private fun playResolvedNumberedChannel(playlistName: String, target: Channel) {
        voiceSearchController?.stopListening()

        // Preserve Option B entry origin and list focus across back-to-back 0-9 channel hops.
        if (!isNumberedFullscreenSession) {
            numberedEntryWasHomeScreen = (flipper?.displayedChild != 1)
            numberedEntryListFocusPos = if (!numberedEntryWasHomeScreen) {
                findFocusedListPosition(channelListView)
            } else {
                -1
            }
        }
        val resolvedTarget = populateNumberedFullscreenLineup(playlistName, target)
        isNumberedFullscreenSession = true

        updateAdapterNumberProviders()
        overlayAdapter?.submitList(numberedFullscreenChannels)

        flipper?.displayedChild = 1
        if (hudController.playerContainer?.visibility != View.VISIBLE) {
            hudController.playerContainer?.visibility = View.VISIBLE
        }
        if (!isFullscreen) {
            toggleFullscreen()
        }
        updateSettingsButtonVisibility()
        playbackController.playChannel(resolvedTarget)
    }

    private fun showPlaylistChannelOptions(channel: Channel) {
        val playlistName = resolveChannelPlaylistName(channel)
        val currentNum = ChannelNumberStore.getNumber(channel, channelNumbersMap, playlistName)
        val options = if (currentNum != null) {
            arrayOf("Change Channel Number ($currentNum)", "Clear Channel Number", "Add to Category")
        } else {
            arrayOf("Set Channel Number", "Add to Category")
        }

        AlertDialog.Builder(this)
            .setTitle(channel.name)
            .setItems(options) { _, which ->
                if (currentNum != null) {
                    when (which) {
                        0 -> showSetChannelNumberDialog(channel, currentNum, playlistName)
                        1 -> clearChannelNumber(channel, playlistName)
                        2 -> playlistController.showAddToCategoryDialog(channel)
                    }
                } else {
                    when (which) {
                        0 -> showSetChannelNumberDialog(channel, null, playlistName)
                        1 -> playlistController.showAddToCategoryDialog(channel)
                    }
                }
            }
            .show()
    }

    private fun showSetChannelNumberDialog(
        channel: Channel,
        existingNumber: Int?,
        playlistName: String?
    ) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 24, 50, 10)
        }
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "Enter number (${ChannelNumberStore.MIN_CHANNEL_NUMBER}-${ChannelNumberStore.MAX_CHANNEL_NUMBER})"
            if (existingNumber != null) {
                setText(existingNumber.toString())
                setSelection(text.length)
            }
        }
        container.addView(input)

        AlertDialog.Builder(this)
            .setTitle("Set Channel Number")
            .setMessage(channel.name)
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val num = input.text.toString().trim().toIntOrNull()
                if (num == null || num !in ChannelNumberStore.MIN_CHANNEL_NUMBER..ChannelNumberStore.MAX_CHANNEL_NUMBER) {
                    Toast.makeText(
                        this,
                        "Enter a valid number (${ChannelNumberStore.MIN_CHANNEL_NUMBER}-${ChannelNumberStore.MAX_CHANNEL_NUMBER})",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                val prevPosition = channels.indexOf(channel).coerceAtLeast(0)
                val replacedKey = ChannelNumberStore.assignNumber(this, channel, num, playlistName)
                channelNumbersMap.clear()
                channelNumbersMap.putAll(ChannelNumberStore.loadNumbers(this))
                refreshPlaylistDisplayOrder(prevPosition)
                val note = if (replacedKey != null) " (reassigned from previous channel)" else ""
                Toast.makeText(this, "Assigned #$num to ${channel.name}$note", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearChannelNumber(channel: Channel, playlistName: String?) {
        val prevPosition = channels.indexOf(channel).coerceAtLeast(0)
        if (ChannelNumberStore.clearNumber(this, channel, playlistName)) {
            channelNumbersMap.clear()
            channelNumbersMap.putAll(ChannelNumberStore.loadNumbers(this))
            refreshPlaylistDisplayOrder(prevPosition)
            Toast.makeText(this, "Cleared channel number", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshPlaylistDisplayOrder(keepFocusPosition: Int = 0) {
        if (!activePlaylistName.isNullOrBlank()) {
            val base = playlistController.getChannelsForPlaylist(activePlaylistName)
                .ifEmpty { allChannels.toList() }
            val sorted = ChannelNumberStore.sortChannelsWithNumbersFirst(
                base,
                channelNumbersMap,
                activePlaylistName
            )
            allChannels.clear()
            allChannels.addAll(sorted)
            if (!isGroupView) {
                filterChannels(searchBar?.text?.toString().orEmpty())
                if (TvManager.isTvMode && channels.isNotEmpty()) {
                    val targetPos = keepFocusPosition.coerceIn(0, channels.lastIndex)
                    channelListView?.post {
                        val lm = channelListView?.layoutManager as? LinearLayoutManager
                        lm?.scrollToPosition(targetPos)
                        channelListView?.post {
                            lm?.findViewByPosition(targetPos)?.requestFocus()
                                ?: channelListView?.requestFocus()
                        }
                    }
                }
            }
        }
        if (isNumberedFullscreenSession) {
            val current = playbackController.currentPlayingChannel
            if (current != null) {
                populateNumberedFullscreenLineup(resolveChannelPlaylistName(current).orEmpty(), current)
                updateAdapterNumberProviders()
                overlayAdapter?.submitList(numberedFullscreenChannels)
            }
        }
    }

    private fun refreshPlaylistCacheIfNeeded() {
        for (name in playlistController.getOrderedPlaylistNames()) {
            if (playlistController.getChannelsForPlaylist(name).isNotEmpty()) continue
            val url = playlistController.findPlaylistUrlByName(name) ?: continue
            if (url.startsWith("app://")) continue
            playlistController.loadSinglePlaylist(url) { parsed ->
                playlistController.updatePlaylistCache(name, parsed)
            }
        }
    }

    private fun setupVoiceSearch() {
        val mic = btnVoiceSearch ?: return
        val input = searchBar ?: return
        voiceSearchController = VoiceSearchController(
            activity = this,
            micButton = mic,
            searchBar = input,
            availableChannelNamesProvider = { allChannels.map { it.name } },
            onRequestAudioPermission = {
                audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            },
            onVoiceQueryCommitted = { query ->
                if (isGroupView) showAllChannels()
                searchRunnable?.let { handler.removeCallbacks(it) }
                filterChannels(query)
                if (TvManager.isTvMode && channels.isNotEmpty()) {
                    channelListView?.post {
                        channelListView?.layoutManager?.findViewByPosition(0)?.requestFocus()
                            ?: channelListView?.requestFocus()
                    }
                }
            }
        )
    }

    private fun setupPlaylistListView(btnAdd: Button?) {
        val displayPlaylists = playlistController.displayPlaylists
        val playlists = playlistController.playlists

        playlistAdapter =
            object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, displayPlaylists) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent) as TextView
                    val item = getItem(position) ?: ""
                    view.text = item.split("|").firstOrNull() ?: "Unknown"
                    view.setTextColor(Color.WHITE)
                    view.textSize = 22f

                    if (TvManager.isTvMode) {
                        view.setPadding(40, 40, 40, 40)
                        view.isFocusable = true
                        view.isFocusableInTouchMode = false
                        view.setOnFocusChangeListener { _, hasFocus ->
                            view.setBackgroundColor(
                                if (hasFocus) Color.parseColor("#888888") else Color.TRANSPARENT
                            )
                        }
                        view.setOnClickListener {
                            loadChannels(item.substringAfter("|", ""), item.substringBefore("|"))
                        }
                        view.setOnLongClickListener {
                            val realIndex = playlists.indexOf(displayPlaylists[position])
                            if (realIndex != -1) {
                                playlistController.showPlaylistOptions(realIndex) {
                                    playlistAdapter?.notifyDataSetChanged()
                                    refreshPlaylistCacheIfNeeded()
                                }
                            }
                            true
                        }
                    } else {
                        view.setPadding(30, 30, 30, 30)
                    }
                    return view
                }
            }
        playlistListView?.adapter = playlistAdapter

        btnAdd?.setOnClickListener {
            playlistController.showAddPlaylistDialog(
                onBrowseFile = { filePickerLauncher.launch(arrayOf("*/*")) },
                onSaved = {
                    playlistAdapter?.notifyDataSetChanged()
                    refreshPlaylistCacheIfNeeded()
                }
            )
        }

        playlistListView?.setOnItemClickListener { _, _, position, _ ->
            if (!TvManager.isTvMode) {
                val item = displayPlaylists[position]
                loadChannels(item.substringAfter("|", ""), item.substringBefore("|"))
            }
        }

        playlistListView?.setOnItemLongClickListener { _, _, position, _ ->
            val realIndex = playlists.indexOf(displayPlaylists[position])
            if (realIndex != -1) {
                playlistController.showPlaylistOptions(realIndex) {
                    playlistAdapter?.notifyDataSetChanged()
                    refreshPlaylistCacheIfNeeded()
                }
            }
            true
        }
    }

    private fun setupSearchAndNavigation() {
        searchBar?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (isGroupView && !s.isNullOrEmpty()) {
                    showAllChannels()
                }
                searchRunnable?.let { handler.removeCallbacks(it) }
                searchRunnable = Runnable { filterChannels(s.toString()) }
                handler.postDelayed(searchRunnable!!, 300)
            }

            override fun afterTextChanged(s: Editable?) {}
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    toggleFullscreen()
                } else if (flipper?.displayedChild == 1) {
                    if (currentGroupFilter != null) {
                        showGroupFolders()
                    } else if (isGroupView) {
                        showAllChannels()
                    } else {
                        searchBar?.setText("")
                        filterChannels("")
                        isShowingFavorites = false
                        currentCategory = null
                        activePlaylistName = null
                        applyChannelNumberDisplayMode(false)
                        isProcessing = false
                        returnToHomeScreen()
                    }
                } else {
                    finish()
                }
            }
        })

        btnShowAll?.setOnClickListener { showAllChannels() }
        btnShowGroups?.setOnClickListener { showGroupFolders() }
    }

    private fun showAllChannels() {
        isGroupView = false
        currentGroupFilter = null

        btnShowAll?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#AA00FF"))
        btnShowAll?.setTextColor(Color.WHITE)
        btnShowGroups?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#333333"))
        btnShowGroups?.setTextColor(Color.parseColor("#AAAAAA"))

        channels.clear()
        channels.addAll(allChannels)
        syncChannelAdapters()
        if (channelListView?.adapter != channelAdapter) {
            channelListView?.adapter = channelAdapter
        }
    }

    private fun showGroupFolders() {
        isGroupView = true
        currentGroupFilter = null

        btnShowGroups?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#AA00FF"))
        btnShowGroups?.setTextColor(Color.WHITE)
        btnShowAll?.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#333333"))
        btnShowAll?.setTextColor(Color.parseColor("#AAAAAA"))

        groupList.clear()
        groupList.addAll(allChannels.map { it.group }.distinct().sorted())
        groupAdapter?.submitList(groupList)
        channelListView?.adapter = groupAdapter
    }

    private fun loadGroupChannels(groupName: String) {
        isGroupView = false
        currentGroupFilter = groupName

        channels.clear()
        channels.addAll(allChannels.filter { it.group == groupName })
        syncChannelAdapters()
        channelListView?.adapter = channelAdapter
        (channelListView?.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
        if (TvManager.isTvMode && channels.isNotEmpty()) {
            channelListView?.post {
                channelListView?.layoutManager?.findViewByPosition(0)?.requestFocus()
                    ?: channelListView?.requestFocus()
            }
        }
    }

    private fun openCategory(catName: String) {
        exitNumberedFullscreenSession()
        currentCategory = catName
        activePlaylistName = null
        applyChannelNumberDisplayMode(false)
        isShowingFavorites = true

        if (TvManager.isTvMode) {
            hudController.playerContainer?.visibility = View.GONE
        }

        updateSettingsButtonVisibility()
        findViewById<View>(R.id.groupFilterBar)?.visibility = View.GONE

        channels.clear()
        channels.addAll(playlistController.resolveCategoryChannels(catName))
        syncChannelAdapters()
        if (channelListView?.adapter != channelAdapter) {
            channelListView?.adapter = channelAdapter
        }
        flipper?.displayedChild = 1

        if (TvManager.isTvMode) {
            channelListView?.post {
                (channelListView?.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                channelListView?.post {
                    channelListView?.layoutManager?.findViewByPosition(0)?.requestFocus()
                        ?: channelListView?.requestFocus()
                }
            }
        }
    }

    private fun syncChannelAdapters() {
        channelAdapter?.submitList(channels)
        if (!isNumberedFullscreenSession) {
            overlayAdapter?.submitList(channels)
        }
    }

    private fun updatePlayerMargins(isFull: Boolean) {
        val container = hudController.playerContainer ?: findViewById(R.id.playerContainer) ?: return
        val params = container.layoutParams as LinearLayout.LayoutParams
        val density = resources.displayMetrics.density
        val topMargin = if (isFull) 0 else (45 * density).toInt()
        params.setMargins(0, topMargin, 0, 0)
        container.layoutParams = params
    }

    private fun showControls() {
        hudController.showControls {
            when (flipper?.displayedChild) {
                1 -> channelListView?.requestFocus()
                0 -> playlistListView?.requestFocus()
                else -> hudController.btnPlay?.requestFocus()
            }
        }
    }

    private fun loadChannels(m3uUrl: String, playlistName: String? = null) {
        if (m3uUrl.startsWith("app://")) {
            val packageName = m3uUrl.substring(6)
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                startActivity(launchIntent)
            } else {
                Toast.makeText(this, "App not found or cannot be opened!", Toast.LENGTH_SHORT).show()
            }
            return
        }

        playlistController.loadSinglePlaylist(m3uUrl) { newChannels ->
            if (TvManager.isTvMode) {
                hudController.playerContainer?.visibility = View.GONE
                hudController.playerContainer?.layoutParams?.height = 0
            }

            updateSettingsButtonVisibility()
            findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE

            if (newChannels.isNotEmpty()) {
                exitNumberedFullscreenSession()
                activePlaylistName = playlistName
                currentCategory = null
                isShowingFavorites = false
                playlistController.updatePlaylistCache(playlistName, newChannels)

                applyChannelNumberDisplayMode(true)

                allChannels.clear()
                allChannels.addAll(
                    ChannelNumberStore.sortChannelsWithNumbersFirst(
                        newChannels,
                        channelNumbersMap,
                        playlistName
                    )
                )

                showAllChannels()
                flipper?.displayedChild = 1
                updateSettingsButtonVisibility()

                if (TvManager.isTvMode) {
                    channelListView?.post {
                        channelListView?.layoutManager?.findViewByPosition(0)?.requestFocus()
                            ?: channelListView?.requestFocus()
                    }
                }
            } else {
                Toast.makeText(this@MainActivity, "Playlist Empty or Failed", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun filterChannels(query: String) {
        val lower = query.lowercase()
        val groupFilter = currentGroupFilter
        channels.clear()
        for (ch in allChannels) {
            if (groupFilter != null && ch.group != groupFilter) continue
            if (lower.isEmpty() || VoiceSearchController.matchesChannelQuery(ch.name, query)) {
                channels.add(ch)
            }
        }

        if (!isGroupView) {
            if (channelListView?.adapter != channelAdapter) {
                channelListView?.adapter = channelAdapter
            }
            syncChannelAdapters()
        }
    }

    private fun releasePlayer() {
        playbackController.release()
        hudController.clearCallbacks()
        handler.removeCallbacks(hideOverlayRunnable)
        pipController.cancelPendingDismissCheck()
    }

    private fun returnToHomeScreen() {
        releasePlayer()
        flipper?.displayedChild = 0
        supportActionBar?.hide()
        showSystemUI()
        voiceSearchController?.stopListening()
        remoteNumberZapper?.clear()
        isProcessing = false
        updateSettingsButtonVisibility()

        if (TvManager.isTvMode) {
            hudController.playerContainer?.visibility = View.GONE
            playlistListView?.post {
                if ((playlistListView?.childCount ?: 0) > 0) {
                    playlistListView?.getChildAt(0)?.requestFocus()
                } else {
                    playlistListView?.requestFocus()
                }
            }
        }
    }

    private fun toggleFullscreen() {
        val container = hudController.playerContainer ?: return
        val params = container.layoutParams ?: return

        if (isFullscreen) {
            val wasNumberedSession = isNumberedFullscreenSession
            val backToHomeFromNumbered = wasNumberedSession && numberedEntryWasHomeScreen
            val restoreListFocusPos = numberedEntryListFocusPos
            val currentChannel = playbackController.currentPlayingChannel

            if (wasNumberedSession) {
                exitNumberedFullscreenSession()
            }

            params.height = (250 * resources.displayMetrics.density).toInt()
            channelListView?.clearFocus()
            channelListView?.stopScroll()
            channelListView?.visibility = View.VISIBLE
            searchContainer?.visibility = View.VISIBLE
            if (currentCategory == null) {
                findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE
            }
            playlistListView?.visibility = View.VISIBLE

            showSystemUI()
            updatePlayerMargins(false)
            supportActionBar?.show()
            isFullscreen = false
            hideOverlayList()
            container.layoutParams = params
            TvManager.handleFullscreenToggle(this, false)
            updateSettingsButtonVisibility()
            hudController.syncFullscreenButtonText(false)

            if (backToHomeFromNumbered) {
                returnToHomeScreen()
                return
            }

            if (TvManager.isTvMode) {
                releasePlayer()
                container.visibility = View.GONE
            }

            if (flipper?.displayedChild == 1 && (TvManager.isTvMode || (!wasNumberedSession && currentChannel != null))) {
                val lm = channelListView?.layoutManager as? LinearLayoutManager
                val targetPos = when {
                    !wasNumberedSession && !isGroupView && currentChannel != null ->
                        findChannelIndex(channels, currentChannel)
                    restoreListFocusPos >= 0 -> restoreListFocusPos
                    else -> lm?.findFirstCompletelyVisibleItemPosition()?.takeIf { it >= 0 }
                        ?: lm?.findFirstVisibleItemPosition()?.coerceAtLeast(0)
                        ?: 0
                }
                if (TvManager.isTvMode) {
                    focusRecyclerViewPosition(
                        rv = channelListView,
                        targetPos = targetPos,
                        scrollToTop = !wasNumberedSession && !isGroupView && currentChannel != null,
                        isOverlay = false
                    )
                } else if (!wasNumberedSession && !isGroupView && currentChannel != null) {
                    lm?.scrollToPositionWithOffset(targetPos, 0)
                }
            }
            return
        } else {
            voiceSearchController?.stopListening()
            channelListFocusListener?.let { channelListView?.removeOnLayoutChangeListener(it) }
            channelListFocusListener = null
            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            channelListView?.visibility = View.GONE
            searchContainer?.visibility = View.GONE
            findViewById<View>(R.id.groupFilterBar)?.visibility = View.GONE
            playlistListView?.visibility = View.GONE

            hideSystemUI()
            updatePlayerMargins(true)
            supportActionBar?.hide()
            isFullscreen = true
        }
        container.layoutParams = params
        TvManager.handleFullscreenToggle(this, isFullscreen)
        updateSettingsButtonVisibility()
        hudController.syncFullscreenButtonText(isFullscreen)
    }

    override fun onDestroy() {
        super.onDestroy()
        voiceSearchController?.release()
        remoteNumberZapper?.clear()
        pipController.unregister()
        EpgManager.onEpgLoaded = null
        releasePlayer()
        playlistController.cancelActiveLoads()
        playlistController.shutdown()
        executor.shutdown()
    }
}
