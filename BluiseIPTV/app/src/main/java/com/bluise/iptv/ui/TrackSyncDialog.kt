package com.bluise.iptv.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.bluise.iptv.R
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.PlayerEngine

@OptIn(UnstableApi::class)
object TrackSyncDialog {

    fun show(
        context: Context,
        player: ExoPlayer?,
        channel: Channel?,
        isTvMode: Boolean,
        onManualVideoOverride: (Boolean) -> Unit
    ) {
        if (player == null) return

        val dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_tracks, null)
        val dialog = AlertDialog.Builder(context).setView(dialogView).create()

        val tabVideo = dialogView.findViewById<TextView>(R.id.tabVideo)
        val tabAudio = dialogView.findViewById<TextView>(R.id.tabAudio)
        val tabSync = dialogView.findViewById<TextView>(R.id.tabSync)
        val listView = dialogView.findViewById<ListView>(R.id.trackListView)
        val syncContainer = dialogView.findViewById<LinearLayout>(R.id.syncControlsContainer)
        val tvSyncOffsetValue = dialogView.findViewById<TextView>(R.id.tvSyncOffsetValue)
        val btnMinus200 = dialogView.findViewById<Button>(R.id.btnSyncMinus200)
        val btnMinus50 = dialogView.findViewById<Button>(R.id.btnSyncMinus50)
        val btnPlus50 = dialogView.findViewById<Button>(R.id.btnSyncPlus50)
        val btnPlus200 = dialogView.findViewById<Button>(R.id.btnSyncPlus200)
        val btnSyncReset = dialogView.findViewById<Button>(R.id.btnSyncReset)
        val btnClose = dialogView.findViewById<Button>(R.id.btnCloseDialog)

        fun updateSyncLabel() {
            val offset = PlayerEngine.getAudioSyncOffsetMs()
            tvSyncOffsetValue.text = when {
                offset > 0L -> "+${offset} ms (Audio Delayed)"
                offset < 0L -> "${offset} ms (Audio Earlier)"
                else -> "0 ms (In Sync)"
            }
        }

        fun selectTab(activeTab: TextView) {
            listOf(tabVideo, tabAudio, tabSync).forEach { tab ->
                val isSelected = (tab == activeTab)
                tab.setTextColor(if (isSelected) Color.RED else Color.GRAY)
                tab.setBackgroundColor(
                    Color.parseColor(if (isSelected) "#333333" else "#252525")
                )
            }
        }

        if (isTvMode) {
            listView.isFocusable = true
            listView.itemsCanFocus = true
            listOf(tabVideo, tabAudio, tabSync, btnMinus200, btnMinus50, btnPlus50, btnPlus200, btnSyncReset, btnClose)
                .forEach { it.isFocusable = true }

            val tabFocusListener = View.OnFocusChangeListener { v, hasFocus ->
                if (hasFocus) {
                    v.setBackgroundColor(Color.parseColor("#888888"))
                } else {
                    val tv = v as TextView
                    v.setBackgroundColor(
                        Color.parseColor(if (tv.currentTextColor == Color.RED) "#333333" else "#252525")
                    )
                }
            }
            tabVideo.onFocusChangeListener = tabFocusListener
            tabAudio.onFocusChangeListener = tabFocusListener
            tabSync.onFocusChangeListener = tabFocusListener
        }

        selectTab(tabVideo)
        loadTracks(context, player, C.TRACK_TYPE_VIDEO, listView, dialog, isTvMode, onManualVideoOverride)

        tabVideo.setOnClickListener {
            selectTab(tabVideo)
            syncContainer.visibility = View.GONE
            listView.visibility = View.VISIBLE
            loadTracks(context, player, C.TRACK_TYPE_VIDEO, listView, dialog, isTvMode, onManualVideoOverride)
        }

        tabAudio.setOnClickListener {
            selectTab(tabAudio)
            syncContainer.visibility = View.GONE
            listView.visibility = View.VISIBLE
            loadTracks(context, player, C.TRACK_TYPE_AUDIO, listView, dialog, isTvMode, onManualVideoOverride)
        }

        tabSync.setOnClickListener {
            selectTab(tabSync)
            listView.visibility = View.GONE
            syncContainer.visibility = View.VISIBLE
            updateSyncLabel()
        }

        fun shiftSync(deltaMs: Long) {
            val updated = PlayerEngine.getAudioSyncOffsetMs() + deltaMs
            if (channel != null) {
                PlayerEngine.setChannelAudioSyncMs(context, channel, updated)
            } else {
                PlayerEngine.setAudioSyncOffsetMs(updated)
            }
            updateSyncLabel()
        }

        btnMinus200.setOnClickListener { shiftSync(-200L) }
        btnMinus50.setOnClickListener { shiftSync(-50L) }
        btnPlus50.setOnClickListener { shiftSync(50L) }
        btnPlus200.setOnClickListener { shiftSync(200L) }
        btnSyncReset.setOnClickListener {
            if (channel != null) {
                PlayerEngine.setChannelAudioSyncMs(context, channel, 0L)
            } else {
                PlayerEngine.setAudioSyncOffsetMs(0L)
            }
            updateSyncLabel()
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun loadTracks(
        context: Context,
        player: ExoPlayer,
        trackType: Int,
        listView: ListView,
        dialog: AlertDialog,
        isTvMode: Boolean,
        onManualVideoOverride: (Boolean) -> Unit
    ) {
        val tracks = player.currentTracks
        val groupList = ArrayList<String>()
        val groupIndexMap = ArrayList<Int>()
        val trackIndexMap = ArrayList<Int>()
        var selectedPosition = -1
        var currentIndex = 0

        if (trackType == C.TRACK_TYPE_VIDEO) {
            groupList.add("Auto")
            groupIndexMap.add(-1)
            trackIndexMap.add(-1)
            var hasVideoOverride = false
            val parameters = player.trackSelectionParameters
            for (i in 0 until tracks.groups.size) {
                val group = tracks.groups[i]
                if (group.type == trackType && parameters.overrides.containsKey(group.mediaTrackGroup)) {
                    hasVideoOverride = true
                    break
                }
            }
            val isAuto = shouldHighlightAutoVideoOption(
                hasVideoOverride = hasVideoOverride,
                forceLowestBitrate = parameters.forceLowestBitrate,
                forceHighestBitrate = parameters.forceHighestSupportedBitrate
            )
            if (isAuto) selectedPosition = 0
            currentIndex++
        }

        for (i in 0 until tracks.groups.size) {
            val group = tracks.groups[i]
            if (group.type == trackType) {
                for (j in 0 until group.length) {
                    val format = group.getTrackFormat(j)
                    if (trackType == C.TRACK_TYPE_VIDEO) {
                        val bitrate = if (format.bitrate > 0) format.bitrate / 1000 else 0
                        groupList.add("${format.width}x${format.height}, ${bitrate}kbps")
                    } else {
                        val lang = format.language ?: "Unknown"
                        val label = format.label ?: ""
                        groupList.add("${lang.uppercase()} $label".trim())
                    }
                    groupIndexMap.add(i)
                    trackIndexMap.add(j)
                    if (selectedPosition == -1 && group.isTrackSelected(j)) {
                        selectedPosition = currentIndex
                    }
                    currentIndex++
                }
            }
        }

        val adapter =
            object : ArrayAdapter<String>(context, R.layout.item_track, R.id.tvTrackName, groupList) {
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val view = super.getView(position, convertView, parent)
                    val rb = view.findViewById<RadioButton>(R.id.rbTrack)
                    rb.isChecked = (position == selectedPosition)

                    if (isTvMode) {
                        view.isFocusable = true
                        view.isFocusableInTouchMode = false
                        rb.isFocusable = false
                        rb.isClickable = false
                        view.setOnFocusChangeListener { _, hasFocus ->
                            view.setBackgroundColor(
                                if (hasFocus) Color.parseColor("#555555") else Color.TRANSPARENT
                            )
                        }
                        view.setOnClickListener {
                            runCatching {
                                applyTrackSelection(
                                    context,
                                    player,
                                    trackType,
                                    position,
                                    groupIndexMap,
                                    trackIndexMap,
                                    tracks,
                                    onManualVideoOverride
                                )
                            }
                            dialog.dismiss()
                        }
                    }
                    return view
                }
            }
        listView.adapter = adapter

        if (!isTvMode) {
            listView.setOnItemClickListener { _, _, position, _ ->
                runCatching {
                    applyTrackSelection(
                        context,
                        player,
                        trackType,
                        position,
                        groupIndexMap,
                        trackIndexMap,
                        tracks,
                        onManualVideoOverride
                    )
                }
                dialog.dismiss()
            }
        }
    }

    private fun applyTrackSelection(
        context: Context,
        player: ExoPlayer,
        trackType: Int,
        position: Int,
        groupIndexMap: ArrayList<Int>,
        trackIndexMap: ArrayList<Int>,
        tracks: Tracks,
        onManualVideoOverride: (Boolean) -> Unit
    ) {
        val groupIndex = groupIndexMap[position]
        val selector = player.trackSelector as? DefaultTrackSelector
        val builder = selector?.buildUponParameters()
            ?: player.trackSelectionParameters.buildUpon()
        if (groupIndex == -1) {
            builder.clearOverridesOfType(trackType)
            if (trackType == C.TRACK_TYPE_VIDEO) {
                onManualVideoOverride(true)
                builder.setForceLowestBitrate(false)
                builder.setForceHighestSupportedBitrate(false)
                if (builder is DefaultTrackSelector.Parameters.Builder) {
                    builder.setViewportSizeToPhysicalDisplaySize(context, true)
                }
            }
        } else {
            val trackIndex = trackIndexMap[position]
            val group = tracks.groups[groupIndex].mediaTrackGroup
            builder.clearOverridesOfType(trackType)
            builder.setOverrideForType(TrackSelectionOverride(group, trackIndex))
            if (trackType == C.TRACK_TYPE_VIDEO) {
                onManualVideoOverride(true)
                builder.setForceLowestBitrate(false)
                builder.setForceHighestSupportedBitrate(false)
            }
        }
        player.trackSelectionParameters = builder.build()
    }

    internal fun shouldHighlightAutoVideoOption(
        hasVideoOverride: Boolean,
        forceLowestBitrate: Boolean,
        forceHighestBitrate: Boolean
    ): Boolean = !hasVideoOverride && !forceLowestBitrate && !forceHighestBitrate
}
