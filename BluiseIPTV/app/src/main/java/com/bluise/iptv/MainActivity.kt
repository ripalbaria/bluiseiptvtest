package com.bluise.iptv

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.Rational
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.ViewFlipper
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.PlayerEngine
import com.bluise.iptv.ui.ChannelAdapter
import com.bluise.iptv.ui.GroupFolderAdapter
import com.bluise.iptv.ui.PlayerGestureController
import com.bluise.iptv.ui.PlaylistCategoryController
import com.bluise.iptv.ui.TrackSyncDialog
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val ACTION_PIP_PLAY_PAUSE = "com.bluise.iptv.ACTION_PIP_PLAY_PAUSE"
        private const val REQUEST_PIP_PLAY_PAUSE = 101
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_PIP_PLAY_PAUSE) {
                togglePlayPause()
            }
        }
    }

    var flipper: ViewFlipper? = null
    var playerView: PlayerView? = null
    var playlistListView: ListView? = null
    var channelListView: RecyclerView? = null
    var overlayChannelListView: RecyclerView? = null
    var playerContainer: FrameLayout? = null
    var controlsContainer: RelativeLayout? = null

    // UI Buttons
    var btnFullscreen: Button? = null
    var customSeekbar: SeekBar? = null
    var updateSeekRunnable: Runnable? = null
    var tvCurrentTime: TextView? = null
    var tvTotalDuration: TextView? = null
    var btnScale: Button? = null
    var btnQuality: Button? = null
    var btnBack: Button? = null
    var btnPlay: Button? = null
    var btnRew: Button? = null
    var btnFwd: Button? = null
    var autoRetryCount = 0
    var btnSettings: Button? = null

    // Group Filter Buttons
    var btnShowAll: Button? = null
    var btnShowGroups: Button? = null

    // EPG OSD Strip
    var epgStripLayout: LinearLayout? = null
    var epgChannelLogo: ImageView? = null
    var epgChannelName: TextView? = null
    var epgCurrentTime: TextView? = null
    var epgCurrentProgress: ProgressBar? = null
    var epgCurrentTitle: TextView? = null
    var epgNextTime: TextView? = null
    var epgNextTitle: TextView? = null

    var searchBar: EditText? = null
    var channelNameOverlay: TextView? = null
    var debugText: TextView? = null
    var playlistAdapter: ArrayAdapter<String>? = null
    var channelAdapter: ChannelAdapter? = null
    var overlayAdapter: ChannelAdapter? = null
    var groupAdapter: GroupFolderAdapter? = null

    var player: ExoPlayer? = null
    var lastPlayedIndex = -1
    var currentPlayingChannel: Channel? = null

    val channels = ArrayList<Channel>()
    val allChannels = ArrayList<Channel>()
    val groupList = ArrayList<String>()
    var isGroupView = false
    var currentGroupFilter: String? = null
    private var currentCategory: String? = null

    var isFullscreen = false
    var isManualTrackOverride = false
    var lastErrorTime = 0L
    var resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    var isShowingFavorites = false
    var isProcessing = false

    private var wasPausedByUser = false
    private var pausedOnStop = false
    private var pendingFirstFrameHaptic = false

    private lateinit var audioManager: AudioManager
    private lateinit var playlistController: PlaylistCategoryController
    private var infoText: TextView? = null

    private val osdTimeFormat = SimpleDateFormat("h:mm a", Locale.getDefault())
    val handler = Handler(Looper.getMainLooper())
    private var searchRunnable: Runnable? = null
    private var retryRunnable: Runnable? = null

    val hideControlsRunnable = Runnable {
        controlsContainer?.visibility = View.GONE
        debugText?.visibility = View.GONE
        updateSeekRunnable?.let { handler.removeCallbacks(it) }
    }

    val hideOverlayRunnable = Runnable {
        overlayChannelListView?.visibility = View.GONE
    }

    val hideInfoRunnable = Runnable { infoText?.visibility = View.GONE }
    val hideChannelNameRunnable = Runnable { channelNameOverlay?.visibility = View.GONE }
    private val pipDismissCheckRunnable = Runnable {
        val inPip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) isInPictureInPictureMode else false
        if (!inPip && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            pauseForBackground()
        }
    }

    val executor = Executors.newFixedThreadPool(4)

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

        try {
            setContentView(R.layout.activity_main)
            supportActionBar?.hide()

            PlayerEngine.configureDohFromPrefs(this)
            playlistController.loadSavedState()

            setupUI()
            updatePlayerMargins(false)
            playlistAdapter?.notifyDataSetChanged()

            isProcessing = playlistController.playlists.isNotEmpty()
            playlistController.forceReloadAllPlaylists {
                isProcessing = false
                if (isShowingFavorites && currentCategory != null) {
                    openCategory(currentCategory!!)
                }
                if (TvManager.isTvMode && playlistController.playlists.isNotEmpty() && flipper?.displayedChild == 0) {
                    playlistListView?.post { playlistListView?.requestFocus() }
                }
            }

            PlayerGestureController(
                activity = this,
                audioManager = audioManager,
                onShowInfo = { showInfo(it) },
                onSingleTap = {
                    if (overlayChannelListView?.visibility == View.VISIBLE) {
                        hideOverlayList()
                    } else if (controlsContainer?.visibility == View.VISIBLE) {
                        controlsContainer?.visibility = View.GONE
                    } else {
                        showControls()
                    }
                }
            ).attach(playerContainer)

            EpgManager.onEpgLoaded = {
                runOnUiThread {
                    channelAdapter?.notifyDataSetChanged()
                    overlayAdapter?.notifyDataSetChanged()
                    if (controlsContainer?.visibility == View.VISIBLE) {
                        updateEpgStrip(currentPlayingChannel)
                    }
                }
            }

            EpgManager.fetchEpgInBackground(this)
            ContextCompat.registerReceiver(
                this,
                pipReceiver,
                IntentFilter(ACTION_PIP_PLAY_PAUSE),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Initialization failed", t)
            Toast.makeText(this, "Startup error: ${t.message}", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(pipDismissCheckRunnable)
        resumeFromBackgroundIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(pipDismissCheckRunnable)
        resumeFromBackgroundIfNeeded()
        PlayerEngine.configureDohFromPrefs(this)
        EpgManager.fetchEpgInBackground(this)
        channelAdapter?.notifyDataSetChanged()
        overlayAdapter?.notifyDataSetChanged()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(pipDismissCheckRunnable)
        pauseForBackground()
    }

    private fun pauseForBackground() {
        val p = player ?: return
        if (p.playWhenReady || p.isPlaying) {
            pausedOnStop = true
            p.pause()
            updatePlayButtonIcon()
        }
    }

    private fun resumeFromBackgroundIfNeeded() {
        if (pausedOnStop && !wasPausedByUser) {
            pausedOnStop = false
            player?.let { p ->
                if (p.playbackState == Player.STATE_IDLE) {
                    p.prepare()
                }
                p.play()
                updatePlayButtonIcon()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isFullscreen && event.action == KeyEvent.ACTION_DOWN) {
            val isControlsVisible = controlsContainer?.visibility == View.VISIBLE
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
                        playPreviousChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        showControls()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                        playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        playPreviousChannel()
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
                        playNextChannel()
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                        playPreviousChannel()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showOverlayList() {
        controlsContainer?.visibility = View.GONE
        overlayChannelListView?.visibility = View.VISIBLE
        if (overlayChannelListView?.adapter != overlayAdapter) {
            overlayChannelListView?.adapter = overlayAdapter
        }

        val currentIndex = channels.indexOf(currentPlayingChannel).coerceAtLeast(0)
        if (channels.isNotEmpty()) {
            (overlayChannelListView?.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(currentIndex, 0)
            overlayChannelListView?.post {
                overlayChannelListView?.layoutManager?.findViewByPosition(currentIndex)?.requestFocus()
                    ?: overlayChannelListView?.requestFocus()
            }
        } else {
            overlayChannelListView?.requestFocus()
        }

        handler.removeCallbacks(hideOverlayRunnable)
        handler.postDelayed(hideOverlayRunnable, 7000)
    }

    private fun hideOverlayList() {
        overlayChannelListView?.visibility = View.GONE
        handler.removeCallbacks(hideOverlayRunnable)
    }

    private fun showInfo(text: String) {
        infoText?.text = text
        infoText?.visibility = View.VISIBLE
        infoText?.bringToFront()
        handler.removeCallbacks(hideInfoRunnable)
        handler.postDelayed(hideInfoRunnable, 1500)
    }

    private fun showChannelNameOverlay(name: String) {
        channelNameOverlay?.text = name
        channelNameOverlay?.visibility = View.VISIBLE
        channelNameOverlay?.bringToFront()
        handler.removeCallbacks(hideChannelNameRunnable)
        handler.postDelayed(hideChannelNameRunnable, 1000)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val p = player
        if (p != null && (p.isPlaying || p.playWhenReady) && flipper?.displayedChild == 1) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    enterPictureInPictureMode(buildPipParams())
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildPipParams(): PictureInPictureParams {
        val p = player
        val isActive = p != null && (p.isPlaying || p.playWhenReady)
        val iconRes = if (isActive) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val label = if (isActive) "Pause" else "Play"
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            REQUEST_PIP_PLAY_PAUSE,
            Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val action = RemoteAction(
            Icon.createWithResource(this, iconRes),
            label,
            label,
            pendingIntent
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
            .setActions(listOf(action))
            .build()
    }

    private fun updatePipParamsIfInPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
            runCatching { setPictureInPictureParams(buildPipParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPiP: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPiP, newConfig)
        if (isInPiP) {
            handler.removeCallbacks(pipDismissCheckRunnable)
            controlsContainer?.visibility = View.GONE
            epgStripLayout?.visibility = View.GONE
            hideOverlayList()
            infoText?.visibility = View.GONE
            channelNameOverlay?.visibility = View.GONE
            searchBar?.visibility = View.GONE
            channelListView?.visibility = View.GONE
            playlistListView?.visibility = View.GONE
            findViewById<View>(R.id.groupFilterBar)?.visibility = View.GONE
            playerContainer?.layoutParams?.height = ViewGroup.LayoutParams.MATCH_PARENT
            updatePlayerMargins(true)
            supportActionBar?.hide()
            updateSettingsButtonVisibility()
        } else {
            if (!isFullscreen) {
                playerContainer?.layoutParams?.height =
                    (250 * resources.displayMetrics.density).toInt()
                channelListView?.visibility = View.VISIBLE
                searchBar?.visibility = View.VISIBLE
                if (currentCategory == null) {
                    findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE
                }
                playlistListView?.visibility = View.VISIBLE
                updatePlayerMargins(false)
                showSystemUI()
                updateSettingsButtonVisibility()
            }
            if (lifecycle.currentState == Lifecycle.State.CREATED) {
                // PiP window dismissed (X button) -> stop audio immediately
                pauseForBackground()
            } else {
                // If OEM delays CREATED/onStop during PiP dismiss, pause within 200ms unless resumed
                handler.removeCallbacks(pipDismissCheckRunnable)
                handler.postDelayed(pipDismissCheckRunnable, 200)
                showControls()
            }
        }
    }

    private fun updateSettingsButtonVisibility() {
        val isInPiP = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            isInPictureInPictureMode
        } else false

        btnSettings?.visibility = when {
            isInPiP -> View.GONE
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

    fun setupUI() {
        flipper = findViewById(R.id.viewFlipper)
        playerView = findViewById(R.id.playerView)
        playlistListView = findViewById(R.id.playlistListView)
        channelListView = findViewById(R.id.channelListView)
        overlayChannelListView = findViewById(R.id.overlayChannelListView)
        playerContainer = findViewById(R.id.playerContainer)
        controlsContainer = findViewById(R.id.controlsContainer)

        btnShowAll = findViewById(R.id.btnShowAll)
        btnShowGroups = findViewById(R.id.btnShowGroups)

        epgStripLayout = findViewById(R.id.epg_strip_layout)
        epgChannelLogo = findViewById(R.id.epg_channel_logo)
        epgChannelName = findViewById(R.id.epg_channel_name)
        epgCurrentTime = findViewById(R.id.epg_current_time)
        epgCurrentProgress = findViewById(R.id.epg_current_progress)
        epgCurrentTitle = findViewById(R.id.epg_current_title)
        epgNextTime = findViewById(R.id.epg_next_time)
        epgNextTitle = findViewById(R.id.epg_next_title)

        channelListView?.layoutManager = LinearLayoutManager(this)
        channelListView?.itemAnimator = null
        overlayChannelListView?.layoutManager = LinearLayoutManager(this)
        overlayChannelListView?.itemAnimator = null

        val onChannelLongClick: (Channel) -> Unit = { ch ->
            val activeCat = currentCategory
            if (activeCat != null) {
                playlistController.showCategoryOptions(activeCat, ch) { openCategory(it) }
            } else {
                playlistController.showAddToCategoryDialog(ch)
            }
        }

        channelAdapter = ChannelAdapter(
            isTvMode = TvManager.isTvMode,
            onChannelClick = { playChannel(it) },
            onChannelLongClick = onChannelLongClick
        )
        overlayAdapter = ChannelAdapter(
            isTvMode = TvManager.isTvMode,
            onChannelClick = { playChannel(it) },
            onChannelLongClick = onChannelLongClick
        )
        groupAdapter = GroupFolderAdapter(TvManager.isTvMode) { groupName ->
            loadGroupChannels(groupName)
        }

        channelListView?.adapter = channelAdapter
        overlayChannelListView?.adapter = overlayAdapter

        if (TvManager.isTvMode) {
            playerContainer?.visibility = View.GONE
            playlistListView?.isFocusable = true
            channelListView?.isFocusable = true
            playlistListView?.itemsCanFocus = true
            overlayChannelListView?.isFocusable = true
            overlayChannelListView?.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            btnShowAll?.isFocusable = true
            btnShowGroups?.isFocusable = true
        }

        infoText = TextView(this).apply {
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

        channelNameOverlay = TextView(this).apply {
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

        btnFullscreen = findViewById(R.id.btnFullscreen)
        btnScale = findViewById(R.id.btnScale)
        btnQuality = findViewById(R.id.btnQuality)
        btnBack = findViewById(R.id.btnBackToPlaylists)
        btnPlay = findViewById(R.id.btnPlay)
        btnRew = findViewById(R.id.btnRew)
        btnFwd = findViewById(R.id.btnFwd)

        customSeekbar = findViewById(R.id.customSeekbar)
        tvCurrentTime = findViewById(R.id.tvCurrentTime)
        tvTotalDuration = findViewById(R.id.tvTotalDuration)

        setupSeekBar()

        searchBar = findViewById(R.id.searchBar)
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
            btnPlay!!, btnRew!!, btnFwd!!,
            btnFullscreen!!, btnScale!!, btnQuality!!, btnBack!!
        )
        TvManager.applyFocusEffect(btnShowAll!!, btnShowGroups!!)

        if (TvManager.isTvMode) {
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

        playerView?.useController = false
        playerView?.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)

        setupPlaylistListView(btnAdd)
        setupSearchAndNavigation()
        setupPlayerButtons()
    }

    private fun setupSeekBar() {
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
                            player?.seekTo(progress.toLong())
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
                    player?.seekTo(seekBar.progress.toLong())
                }
                showControls()
            }
        })

        updateSeekRunnable = object : Runnable {
            override fun run() {
                val p = player
                if (p != null && controlsContainer?.visibility == View.VISIBLE) {
                    val duration = p.duration
                    val position = p.currentPosition
                    val isLive = p.isCurrentMediaItemLive

                    if (!isLive && duration > 0 && duration != C.TIME_UNSET) {
                        customSeekbar?.max = duration.toInt()
                        customSeekbar?.keyProgressIncrement = 10_000
                        customSeekbar?.isEnabled = true
                        customSeekbar?.isFocusable = TvManager.isTvMode
                        tvTotalDuration?.text = formatTime(duration)
                        if (!isUserSeeking) {
                            customSeekbar?.progress = position.toInt()
                            tvCurrentTime?.text = formatTime(position)
                        }
                    } else {
                        customSeekbar?.progress = 0
                        customSeekbar?.isEnabled = false
                        customSeekbar?.isFocusable = false
                        tvTotalDuration?.text = "00:00"
                        tvCurrentTime?.text = "00:00"
                    }

                    updateEpgStrip(currentPlayingChannel)
                    handler.removeCallbacks(this)
                    handler.postDelayed(this, 1000)
                }
            }
        }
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
                        view.setOnClickListener { loadChannels(item.split("|").last()) }
                        view.setOnLongClickListener {
                            val realIndex = playlists.indexOf(displayPlaylists[position])
                            if (realIndex != -1) {
                                playlistController.showPlaylistOptions(realIndex) {
                                    playlistAdapter?.notifyDataSetChanged()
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
                onSaved = { playlistAdapter?.notifyDataSetChanged() }
            )
        }

        playlistListView?.setOnItemClickListener { _, _, position, _ ->
            if (!TvManager.isTvMode) {
                val item = displayPlaylists[position]
                loadChannels(item.split("|").last())
            }
        }

        playlistListView?.setOnItemLongClickListener { _, _, position, _ ->
            val realIndex = playlists.indexOf(displayPlaylists[position])
            if (realIndex != -1) {
                playlistController.showPlaylistOptions(realIndex) {
                    playlistAdapter?.notifyDataSetChanged()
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
                        releasePlayer()
                        flipper?.displayedChild = 0
                        supportActionBar?.hide()
                        showSystemUI()
                        searchBar?.setText("")
                        filterChannels("")
                        isShowingFavorites = false
                        currentCategory = null
                        isProcessing = false
                        updateSettingsButtonVisibility()

                        if (TvManager.isTvMode) {
                            playerContainer?.visibility = View.GONE
                            playlistListView?.post {
                                if ((playlistListView?.childCount ?: 0) > 0) {
                                    playlistListView?.getChildAt(0)?.requestFocus()
                                } else {
                                    playlistListView?.requestFocus()
                                }
                            }
                        }
                    }
                } else {
                    finish()
                }
            }
        })

        btnBack?.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        btnShowAll?.setOnClickListener { showAllChannels() }
        btnShowGroups?.setOnClickListener { showGroupFolders() }
    }

    private fun setupPlayerButtons() {
        btnFullscreen?.setOnClickListener { toggleFullscreen(); showControls() }
        btnQuality?.setOnClickListener {
            TrackSyncDialog.show(this, player, currentPlayingChannel, TvManager.isTvMode) { manual ->
                isManualTrackOverride = manual
            }
            showControls()
        }

        btnPlay?.setOnClickListener {
            togglePlayPause()
            showControls()
        }

        btnRew?.setOnClickListener { playPreviousChannel(); showControls() }
        btnFwd?.setOnClickListener { playNextChannel(); showControls() }

        btnScale?.setOnClickListener {
            showControls()
            if (playerView != null) {
                resizeMode = when (resizeMode) {
                    AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                    AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                }
                playerView?.resizeMode = resizeMode
            }
        }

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

    fun showAllChannels() {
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

    fun showGroupFolders() {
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

    fun loadGroupChannels(groupName: String) {
        isGroupView = false
        currentGroupFilter = groupName

        channels.clear()
        channels.addAll(allChannels.filter { it.group == groupName })
        syncChannelAdapters()
        channelListView?.adapter = channelAdapter
        (channelListView?.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
    }

    private fun openCategory(catName: String) {
        currentCategory = catName
        isShowingFavorites = true

        if (TvManager.isTvMode) {
            playerContainer?.visibility = View.GONE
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
        overlayAdapter?.submitList(channels)
    }

    fun updatePlayerMargins(isFull: Boolean) {
        val container = findViewById<FrameLayout>(R.id.playerContainer) ?: return
        val params = container.layoutParams as LinearLayout.LayoutParams
        val density = resources.displayMetrics.density
        val topMargin = if (isFull) 0 else (45 * density).toInt()
        params.setMargins(0, topMargin, 0, 0)
        container.layoutParams = params
    }

    fun showControls() {
        controlsContainer?.visibility = View.VISIBLE
        debugText?.visibility = View.VISIBLE

        handler.removeCallbacks(hideControlsRunnable)
        handler.postDelayed(hideControlsRunnable, 7000)

        updateSeekRunnable?.let {
            handler.removeCallbacks(it)
            handler.post(it)
        }

        if (TvManager.isTvMode) {
            if (isFullscreen) {
                val current = currentFocus
                if (current != btnPlay && current != btnRew && current != btnFwd &&
                    current != btnScale && current != btnQuality && current != btnFullscreen &&
                    current != customSeekbar
                ) {
                    btnPlay?.requestFocus()
                }
            } else if (currentFocus == null) {
                when (flipper?.displayedChild) {
                    1 -> channelListView?.requestFocus()
                    0 -> playlistListView?.requestFocus()
                    else -> btnPlay?.requestFocus()
                }
            }
        }
    }

    fun playChannel(channel: Channel) {
        if (channel.url.isEmpty()) return

        hideOverlayList()

        isManualTrackOverride = false
        wasPausedByUser = false
        pausedOnStop = false
        pendingFirstFrameHaptic = true
        lastErrorTime = 0L
        autoRetryCount = 0

        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null

        try {
            currentPlayingChannel = channel
            lastPlayedIndex = allChannels.indexOf(channel)

            if (debugText == null && playerContainer != null) {
                debugText = TextView(this).apply {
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

            if (player == null) {
                player = PlayerEngine.createPlayer(this)
                playerView?.player = player
                playerView?.controllerAutoShow = false

                player?.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        updatePlayButtonIcon()
                        playerView?.keepScreenOn = isPlaying
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        updatePlayButtonIcon()
                    }

                    override fun onRenderedFirstFrame() {
                        if (pendingFirstFrameHaptic) {
                            pendingFirstFrameHaptic = false
                            triggerFirstFrameHaptic()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        playerView?.post {
                            playerView?.findViewById<TextView>(
                                androidx.media3.ui.R.id.exo_error_message
                            )?.visibility = View.GONE
                        }
                        val errorDetail = error.cause?.message ?: error.errorCodeName
                        val maxRetries = 3

                        if (autoRetryCount < maxRetries) {
                            autoRetryCount++
                            Toast.makeText(
                                this@MainActivity,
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
                                    this@MainActivity,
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
                            val format = (eventPlayer as? ExoPlayer)?.videoFormat ?: return
                            var br = if (format.bitrate > 0) format.bitrate / 1000 else 0
                            if (br == 0) {
                                br = resolveBitrateFromTracks(eventPlayer, format.id, format.width, format.height)
                            }
                            val info = "${format.width}x${format.height} | ${br}kbps"
                            if (info.isNotEmpty() && debugText?.text != info) {
                                runOnUiThread {
                                    debugText?.text = info
                                    debugText?.visibility = View.VISIBLE
                                    handler.removeCallbacks(hideControlsRunnable)
                                    handler.postDelayed(hideControlsRunnable, 3000)
                                }
                            }
                        }
                    }

                    override fun onTracksChanged(tracks: Tracks) {
                        if (isManualTrackOverride) return
                        val prefs = getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)
                        val videoMode = prefs.getInt("video_mode", 0)
                        if (videoMode != 1 && videoMode != 2) return

                        var targetBitrate = if (videoMode == 1) Int.MAX_VALUE else -1
                        var targetGroupIndex = -1
                        var targetTrackIndex = -1

                        for (i in 0 until tracks.groups.size) {
                            val group = tracks.groups[i]
                            if (group.type == C.TRACK_TYPE_VIDEO) {
                                for (j in 0 until group.length) {
                                    val bit = group.getTrackFormat(j).bitrate
                                    if (bit > 0) {
                                        if ((videoMode == 1 && bit < targetBitrate) ||
                                            (videoMode == 2 && bit > targetBitrate)
                                        ) {
                                            targetBitrate = bit
                                            targetGroupIndex = i
                                            targetTrackIndex = j
                                        }
                                    }
                                }
                            }
                        }

                        if (targetGroupIndex != -1 && targetTrackIndex != -1) {
                            val groupWrapper = tracks.groups[targetGroupIndex]
                            val targetGroup = groupWrapper.mediaTrackGroup
                            val currentParams = player!!.trackSelectionParameters
                            val overrideConfig = currentParams.overrides[targetGroup]
                            val isAlreadySelected = groupWrapper.isTrackSelected(targetTrackIndex)
                            val isAlreadyLocked = overrideConfig != null &&
                                overrideConfig.trackIndices.contains(targetTrackIndex)

                            if (!isAlreadySelected && !isAlreadyLocked) {
                                val builder = currentParams.buildUpon()
                                builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                                builder.setOverrideForType(TrackSelectionOverride(targetGroup, targetTrackIndex))
                                player!!.trackSelectionParameters = builder.build()
                            }
                        }
                    }
                })
            }

            val channelPrefs = getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)
            val videoMode = channelPrefs.getInt("video_mode", 0)

            val trackBuilder = player!!.trackSelectionParameters.buildUpon()
            trackBuilder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            trackBuilder.setPreferredAudioLanguages("hi", "en")
            trackBuilder.setForceHighestSupportedBitrate(videoMode == 2)
            player!!.trackSelectionParameters = trackBuilder.build()

            PlayerEngine.playChannel(this, player!!, channel)

            showControls()
            showChannelNameOverlay(channel.name)
            playerContainer?.visibility = View.VISIBLE
            btnSettings?.visibility = View.GONE
            if (TvManager.isTvMode && !isFullscreen) {
                toggleFullscreen()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to play channel ${channel.name}", e)
        }
    }

    private fun togglePlayPause() {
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
        updatePlayButtonIcon()
        updatePipParamsIfInPip()
    }

    private fun updatePlayButtonIcon() {
        val p = player
        val active = p != null && (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING))
        btnPlay?.text = if (active) "||" else "▶"
        updatePipParamsIfInPip()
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

    fun loadChannels(m3uUrl: String) {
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
                playerContainer?.visibility = View.GONE
                playerContainer?.layoutParams?.height = 0
            }

            updateSettingsButtonVisibility()
            findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE

            if (newChannels.isNotEmpty()) {
                allChannels.clear()
                allChannels.addAll(newChannels)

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

    fun filterChannels(query: String) {
        val lower = query.lowercase()
        channels.clear()
        if (lower.isEmpty()) {
            channels.addAll(allChannels)
        } else {
            for (ch in allChannels) {
                if (ch.name.lowercase().contains(lower)) channels.add(ch)
            }
        }

        if (!isGroupView) {
            if (channelListView?.adapter != channelAdapter) {
                channelListView?.adapter = channelAdapter
            }
            syncChannelAdapters()
        }
    }

    fun releasePlayer() {
        wasPausedByUser = false
        pausedOnStop = false
        pendingFirstFrameHaptic = false

        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null

        updateSeekRunnable?.let { handler.removeCallbacks(it) }
        handler.removeCallbacks(hideControlsRunnable)
        handler.removeCallbacks(hideOverlayRunnable)
        handler.removeCallbacks(hideInfoRunnable)
        handler.removeCallbacks(hideChannelNameRunnable)
        handler.removeCallbacks(pipDismissCheckRunnable)

        player?.release()
        player = null
        PlayerEngine.release()
    }

    private fun triggerFirstFrameHaptic() {
        if (TvManager.isTvMode) return
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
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
                vibrator.vibrate(10L)
            }
        }
    }

    private fun playNextChannel() {
        if (channels.isEmpty()) return
        val currentIndex = resolveCurrentChannelIndex()
        val nextIndex = if (currentIndex != -1 && currentIndex < channels.size - 1) currentIndex + 1 else 0
        playChannel(channels[nextIndex])
        channelListView?.smoothScrollToPosition(nextIndex)
    }

    private fun playPreviousChannel() {
        if (channels.isEmpty()) return
        val currentIndex = resolveCurrentChannelIndex()
        val prevIndex = if (currentIndex > 0) currentIndex - 1 else channels.size - 1
        playChannel(channels[prevIndex])
        channelListView?.smoothScrollToPosition(prevIndex)
    }

    private fun resolveCurrentChannelIndex(): Int {
        val idx = channels.indexOf(currentPlayingChannel)
        if (idx != -1) return idx
        val currentUrl = player?.currentMediaItem?.localConfiguration?.uri?.toString() ?: ""
        return channels.indexOfFirst { it.url == currentUrl }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(pipReceiver) }
        EpgManager.onEpgLoaded = null
        releasePlayer()
        playlistController.shutdown()
        executor.shutdown()
    }

    fun toggleFullscreen() {
        val params = playerContainer?.layoutParams ?: return

        if (isFullscreen) {
            params.height = (250 * resources.displayMetrics.density).toInt()
            channelListView?.visibility = View.VISIBLE
            searchBar?.visibility = View.VISIBLE
            if (currentCategory == null) {
                findViewById<View>(R.id.groupFilterBar)?.visibility = View.VISIBLE
            }
            playlistListView?.visibility = View.VISIBLE

            showSystemUI()
            updatePlayerMargins(false)
            supportActionBar?.show()
            isFullscreen = false
            hideOverlayList()

            if (TvManager.isTvMode) {
                releasePlayer()
                playerContainer?.visibility = View.GONE

                if (flipper?.displayedChild == 1 && currentPlayingChannel != null) {
                    channelListView?.post {
                        val scrollPos = channels.indexOf(currentPlayingChannel).coerceAtLeast(0)
                        (channelListView?.layoutManager as? LinearLayoutManager)
                            ?.scrollToPositionWithOffset(scrollPos, 0)
                        channelListView?.requestFocus()
                    }
                }
            }
        } else {
            params.height = ViewGroup.LayoutParams.MATCH_PARENT
            channelListView?.visibility = View.GONE
            searchBar?.visibility = View.GONE
            findViewById<View>(R.id.groupFilterBar)?.visibility = View.GONE
            playlistListView?.visibility = View.GONE

            hideSystemUI()
            updatePlayerMargins(true)
            supportActionBar?.hide()
            isFullscreen = true
        }
        playerContainer?.layoutParams = params
        TvManager.handleFullscreenToggle(this, isFullscreen)
        updateSettingsButtonVisibility()

        btnFullscreen?.post {
            if (controlsContainer?.visibility == View.VISIBLE) {
                btnFullscreen?.visibility = View.VISIBLE
                btnFullscreen?.alpha = 1.0f
            }
            btnFullscreen?.text = if (isFullscreen) "X" else "[ ]"
            btnFullscreen?.requestLayout()
        }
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

    private fun updateEpgStrip(channel: Channel?) {
        if (channel == null || (!isFullscreen && !TvManager.isTvMode)) {
            epgStripLayout?.visibility = View.GONE
            return
        }

        epgChannelName?.text = channel.name

        if (!channel.logoUrl.isNullOrEmpty()) {
            epgChannelLogo?.let {
                Glide.with(this)
                    .load(channel.logoUrl)
                    .apply(
                        RequestOptions()
                            .placeholder(android.R.drawable.ic_menu_gallery)
                            .error(android.R.drawable.ic_menu_gallery)
                            .override(100, 100)
                    )
                    .into(it)
            }
        } else {
            epgChannelLogo?.setImageResource(android.R.drawable.ic_menu_gallery)
        }

        val (currentShow, nextShow) = EpgManager.getCurrentAndNextProgram(channel.tvgId, channel.name)

        if (currentShow != null) {
            epgStripLayout?.visibility = View.VISIBLE

            val startStr = osdTimeFormat.format(Date(currentShow.startMs))
            val endStr = osdTimeFormat.format(Date(currentShow.endMs))

            epgCurrentTime?.text = "$startStr - $endStr"
            epgCurrentTitle?.text = currentShow.title

            val now = System.currentTimeMillis()
            val totalDuration = currentShow.endMs - currentShow.startMs
            val elapsed = now - currentShow.startMs

            if (totalDuration > 0 && elapsed > 0) {
                epgCurrentProgress?.progress = ((elapsed.toFloat() / totalDuration.toFloat()) * 100).toInt()
            } else {
                epgCurrentProgress?.progress = 0
            }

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
            epgStripLayout?.visibility = View.GONE
        }
    }
}
