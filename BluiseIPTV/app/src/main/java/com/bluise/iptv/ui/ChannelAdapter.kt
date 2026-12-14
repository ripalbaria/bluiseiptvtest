package com.bluise.iptv.ui

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bluise.iptv.R
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.EpgManager
import com.bluise.iptv.core.EpgProgram
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChannelAdapter(
    private val isTvMode: Boolean,
    private val onChannelClick: (Channel) -> Unit,
    private val onChannelLongClick: (Channel) -> Unit,
    private val onCatchupProgramClick: ((Channel, EpgProgram) -> Unit)? = null,
    private val onLiveStartOverClick: ((Channel, EpgProgram) -> Unit)? = null,
    private val maxEpgCards: Int = if (isTvMode) 5 else 12
) : RecyclerView.Adapter<ChannelAdapter.ChannelViewHolder>() {

    private val items = ArrayList<Channel>()
    private var channelNumberProvider: ((Channel) -> Int?)? = null
    private val epgViewPool = RecyclerView.RecycledViewPool().apply {
        setMaxRecycledViews(0, 90)
    }
    private val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
    private val dayFormat = SimpleDateFormat("dd MMM", Locale.getDefault())
    private val dayKeyFormat = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    private val timeLabelCache = HashMap<Long, String>(128)
    private val glideOptions = RequestOptions()
        .placeholder(android.R.drawable.ic_menu_gallery)
        .error(android.R.drawable.ic_menu_gallery)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .dontAnimate()
        .override(120, 80)

    fun setChannelNumberProvider(provider: ((Channel) -> Int?)?) {
        channelNumberProvider = provider
    }

    fun submitList(newItems: List<Channel>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ChannelViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.list_item_channel, parent, false)
        return ChannelViewHolder(view)
    }

    override fun onBindViewHolder(holder: ChannelViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun onViewRecycled(holder: ChannelViewHolder) {
        super.onViewRecycled(holder)
        holder.clearPendingImage()
    }

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val imgLogo: ImageView = itemView.findViewById(R.id.imgLogo)
        private val tvChannelName: TextView = itemView.findViewById(R.id.tvChannelName)
        private val tvProgramFallback: TextView = itemView.findViewById(R.id.tvProgramFallback)
        private val rvChannelEpg: RecyclerView = itemView.findViewById(R.id.rvChannelEpg)
        private val focusBackground = ColorDrawable(Color.TRANSPARENT)
        private val epgAdapter = EpgTimelineAdapter(timeFormat, dayFormat, dayKeyFormat, timeLabelCache)

        init {
            rvChannelEpg.layoutManager =
                LinearLayoutManager(itemView.context, LinearLayoutManager.HORIZONTAL, false).apply {
                    isItemPrefetchEnabled = true
                    setInitialPrefetchItemCount(maxEpgCards.coerceAtMost(5))
                    setRecycleChildrenOnDetach(true)
                }
            rvChannelEpg.setRecycledViewPool(epgViewPool)
            rvChannelEpg.adapter = epgAdapter
            rvChannelEpg.itemAnimator = null

            if (isTvMode) {
                itemView.isFocusable = true
                itemView.isFocusableInTouchMode = false
                if (itemView is ViewGroup) {
                    itemView.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
                rvChannelEpg.isFocusable = false
                itemView.background = focusBackground
                itemView.setOnFocusChangeListener { _, hasFocus ->
                    focusBackground.color = if (hasFocus) COLOR_ROW_FOCUSED else Color.TRANSPARENT
                    epgAdapter.setRowFocused(hasFocus, rvChannelEpg)
                }
            }
        }

        fun clearPendingImage() {
            Glide.with(itemView).clear(imgLogo)
        }

        fun bind(channel: Channel) {
            if (isTvMode) {
                focusBackground.color = if (itemView.hasFocus()) COLOR_ROW_FOCUSED else Color.TRANSPARENT
            }
            val assignedNumber = channelNumberProvider?.invoke(channel)
            tvChannelName.text = if (assignedNumber != null) {
                "[$assignedNumber] ${channel.name}"
            } else {
                channel.name
            }
            tvChannelName.setTextColor(Color.WHITE)

            if (!channel.logoUrl.isNullOrEmpty()) {
                Glide.with(itemView)
                    .load(channel.logoUrl)
                    .apply(glideOptions)
                    .into(imgLogo)
            } else {
                Glide.with(itemView).clear(imgLogo)
                imgLogo.setImageResource(android.R.drawable.ic_menu_gallery)
            }

            val nowMs = System.currentTimeMillis()
            val allowCatchup = !isTvMode && channel.hasCatchupSupport()
            val timeline = EpgManager.getTimelineWithCatchup(
                tvgId = channel.tvgId,
                channelName = channel.name,
                catchupDays = if (allowCatchup) channel.catchupDays else 0,
                maxUpcoming = maxEpgCards,
                nowMs = nowMs
            )

            if (timeline.programs.isNotEmpty()) {
                tvProgramFallback.visibility = View.GONE
                rvChannelEpg.visibility = View.VISIBLE
                epgAdapter.submit(
                    newPrograms = timeline.programs,
                    liveIndex = timeline.liveIndex,
                    channelHasCatchup = allowCatchup,
                    isRowFocused = !isTvMode || itemView.hasFocus(),
                    nowMs = nowMs,
                    onLiveOrFutureClick = { onChannelClick(channel) },
                    onCatchupClick = { prog ->
                        onCatchupProgramClick?.invoke(channel, prog) ?: onChannelClick(channel)
                    },
                    onLiveLongClick = { prog ->
                        onLiveStartOverClick?.invoke(channel, prog) ?: onChannelLongClick(channel)
                    },
                    onCardLongClick = { onChannelLongClick(channel) }
                )
                val scrollTarget = when {
                    timeline.liveIndex >= 0 -> timeline.liveIndex
                    else -> timeline.programs.lastIndex.coerceAtLeast(0)
                }
                val innerLm = rvChannelEpg.layoutManager as? LinearLayoutManager
                if (scrollTarget > 0) {
                    innerLm?.scrollToPositionWithOffset(scrollTarget, 0)
                } else if (rvChannelEpg.canScrollHorizontally(-1)) {
                    innerLm?.scrollToPositionWithOffset(0, 0)
                }
            } else {
                tvProgramFallback.text = "No EPG teleguide"
                tvProgramFallback.visibility = View.VISIBLE
                rvChannelEpg.visibility = View.GONE
            }

            itemView.setOnClickListener { onChannelClick(channel) }
            itemView.setOnLongClickListener {
                onChannelLongClick(channel)
                true
            }
        }
    }

    private class EpgTimelineAdapter(
        private val timeFormat: SimpleDateFormat,
        private val dayFormat: SimpleDateFormat,
        private val dayKeyFormat: SimpleDateFormat,
        private val timeLabelCache: HashMap<Long, String>
    ) : RecyclerView.Adapter<EpgTimelineAdapter.EpgViewHolder>() {

        private val programs = ArrayList<EpgProgram>()
        private var liveIndex: Int = -1
        private var channelHasCatchup: Boolean = false
        private var isRowFocused: Boolean = true
        private var nowMs: Long = 0L
        private var todayKey: String = ""
        private var yesterdayKey: String = ""
        private var onLiveOrFutureClick: (() -> Unit)? = null
        private var onCatchupClick: ((EpgProgram) -> Unit)? = null
        private var onLiveLongClick: ((EpgProgram) -> Unit)? = null
        private var onCardLongClick: (() -> Unit)? = null

        fun setRowFocused(focused: Boolean, parentRv: RecyclerView) {
            if (isRowFocused == focused) return
            isRowFocused = focused
            if (liveIndex in programs.indices) {
                val holder = parentRv.findViewHolderForAdapterPosition(liveIndex) as? EpgViewHolder
                if (holder != null && holder.isLiveItem) {
                    holder.tvTitle.ellipsize =
                        if (focused) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
                    holder.tvTitle.isSelected = focused
                }
            }
        }

        private fun formatMinuteTime(timeMs: Long): String {
            val minuteBucket = timeMs / 60_000L
            timeLabelCache[minuteBucket]?.let { return it }
            if (timeLabelCache.size > 512) {
                timeLabelCache.clear()
            }
            return timeFormat.format(Date(timeMs)).also { timeLabelCache[minuteBucket] = it }
        }

        fun submit(
            newPrograms: List<EpgProgram>,
            liveIndex: Int,
            channelHasCatchup: Boolean,
            isRowFocused: Boolean,
            nowMs: Long,
            onLiveOrFutureClick: () -> Unit,
            onCatchupClick: (EpgProgram) -> Unit,
            onLiveLongClick: (EpgProgram) -> Unit,
            onCardLongClick: () -> Unit
        ) {
            this.onLiveOrFutureClick = onLiveOrFutureClick
            this.onCatchupClick = onCatchupClick
            this.onLiveLongClick = onLiveLongClick
            this.onCardLongClick = onCardLongClick

            val sameMinute = (this.nowMs / 60_000L) == (nowMs / 60_000L)
            if (sameMinute &&
                this.liveIndex == liveIndex &&
                this.channelHasCatchup == channelHasCatchup &&
                this.isRowFocused == isRowFocused &&
                programs.isNotEmpty() &&
                programs == newPrograms
            ) {
                return
            }

            programs.clear()
            programs.addAll(newPrograms)
            this.liveIndex = liveIndex
            this.channelHasCatchup = channelHasCatchup
            this.isRowFocused = isRowFocused
            this.nowMs = nowMs
            if (channelHasCatchup) {
                this.todayKey = dayKeyFormat.format(Date(nowMs))
                this.yesterdayKey = dayKeyFormat.format(Date(nowMs - 86_400_000L))
            }
            notifyDataSetChanged()
        }

        override fun getItemCount(): Int = programs.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpgViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_epg_program, parent, false)
            return EpgViewHolder(view)
        }

        override fun onBindViewHolder(holder: EpgViewHolder, position: Int) {
            val prog = programs[position]
            val isPastCatchup = prog.endMs > 0L && prog.endMs <= nowMs
            val isLive = prog.startMs <= nowMs && (prog.endMs == 0L || nowMs < prog.endMs)
            val anchorProg = if (liveIndex in programs.indices) programs[liveIndex] else null
            val anchorIsLive = anchorProg != null &&
                anchorProg.startMs <= nowMs &&
                (anchorProg.endMs == 0L || nowMs < anchorProg.endMs)
            val isNext = !isPastCatchup && !isLive && liveIndex >= 0 && (
                (!anchorIsLive && position == liveIndex) ||
                    (anchorIsLive && position == liveIndex + 1)
                )

            holder.isLiveItem = isLive
            holder.tvTitle.text = prog.title
            holder.tvTitle.setTextColor(
                when {
                    isLive -> COLOR_TITLE_LIVE
                    isPastCatchup -> COLOR_TITLE_PAST
                    else -> COLOR_TITLE_UPCOMING
                }
            )

            val activeMarquee = isLive && isRowFocused
            if (activeMarquee) {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.MARQUEE
                holder.tvTitle.isSelected = true
            } else {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.END
                holder.tvTitle.isSelected = false
            }

            val sTime = formatMinuteTime(prog.startMs)
            val eTime = if (prog.endMs > 0L) formatMinuteTime(prog.endMs) else ""
            val timeRange = if (eTime.isNotEmpty()) "$sTime - $eTime" else sTime
            val startDayKey = if (isPastCatchup) dayKeyFormat.format(Date(prog.startMs)) else ""
            holder.tvTime.text = when {
                !isPastCatchup || startDayKey == todayKey -> timeRange
                startDayKey == yesterdayKey -> "Yest · $timeRange"
                else -> "${dayFormat.format(Date(prog.startMs))} · $timeRange"
            }
            holder.tvTime.setTextColor(
                when {
                    isLive -> COLOR_TIME_LIVE
                    isPastCatchup -> COLOR_TIME_PAST
                    else -> COLOR_TIME_UPCOMING
                }
            )

            when {
                isLive -> {
                    holder.tvBadge.text = "LIVE"
                    holder.tvBadge.setTextColor(COLOR_BADGE_LIVE)
                    holder.tvBadge.visibility = View.VISIBLE
                }
                isPastCatchup -> {
                    holder.tvBadge.text = "↺ CATCHUP"
                    holder.tvBadge.setTextColor(COLOR_BADGE_CATCHUP)
                    holder.tvBadge.visibility = View.VISIBLE
                }
                isNext -> {
                    holder.tvBadge.text = "NEXT"
                    holder.tvBadge.setTextColor(COLOR_BADGE_NEXT)
                    holder.tvBadge.visibility = View.VISIBLE
                }
                else -> {
                    holder.tvBadge.visibility = View.GONE
                }
            }

            if (isLive && prog.endMs > prog.startMs) {
                val total = prog.endMs - prog.startMs
                val elapsed = (nowMs - prog.startMs).coerceAtLeast(0L)
                val pct = ((elapsed.toFloat() / total.toFloat()) * 100f).toInt().coerceIn(0, 100)
                holder.pbProgress.progress = pct
                holder.pbProgress.visibility = View.VISIBLE
            } else {
                holder.pbProgress.progress = 0
                holder.pbProgress.visibility = View.INVISIBLE
            }

            holder.itemView.setOnClickListener {
                if (isPastCatchup && channelHasCatchup) {
                    onCatchupClick?.invoke(prog)
                } else {
                    onLiveOrFutureClick?.invoke()
                }
            }
            holder.itemView.setOnLongClickListener {
                if (isLive && channelHasCatchup) {
                    onLiveLongClick?.invoke(prog)
                } else {
                    onCardLongClick?.invoke()
                }
                true
            }
        }

        override fun onViewAttachedToWindow(holder: EpgViewHolder) {
            super.onViewAttachedToWindow(holder)
            val activeMarquee = holder.isLiveItem && isRowFocused
            if (activeMarquee) {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.MARQUEE
                holder.tvTitle.isSelected = false
                holder.tvTitle.isSelected = true
            } else {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.END
                holder.tvTitle.isSelected = false
            }
        }

        class EpgViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            var isLiveItem: Boolean = false
            val tvBadge: TextView = itemView.findViewById(R.id.tvEpgBadge)
            val tvTitle: TextView = itemView.findViewById(R.id.tvEpgItemTitle)
            val tvTime: TextView = itemView.findViewById(R.id.tvEpgItemTime)
            val pbProgress: ProgressBar = itemView.findViewById(R.id.pbEpgItemProgress)
        }
    }

    companion object {
        private val COLOR_ROW_FOCUSED = Color.parseColor("#888888")
        private val COLOR_TITLE_LIVE = Color.parseColor("#D8D8D8")
        private val COLOR_TITLE_PAST = Color.parseColor("#D0D0D0")
        private val COLOR_TITLE_UPCOMING = Color.parseColor("#B0B0B0")
        private val COLOR_TIME_LIVE = Color.parseColor("#AAAAAA")
        private val COLOR_TIME_PAST = Color.parseColor("#8FA3A3")
        private val COLOR_TIME_UPCOMING = Color.parseColor("#888888")
        private val COLOR_BADGE_LIVE = Color.parseColor("#B8922A")
        private val COLOR_BADGE_CATCHUP = Color.parseColor("#4DB6AC")
        private val COLOR_BADGE_NEXT = Color.parseColor("#9E7F26")
    }
}

class GroupFolderAdapter(
    private val isTvMode: Boolean,
    private val onGroupClick: (String) -> Unit
) : RecyclerView.Adapter<GroupFolderAdapter.GroupViewHolder>() {

    private val groups = ArrayList<String>()

    fun submitList(newGroups: List<String>) {
        groups.clear()
        groups.addAll(newGroups)
        notifyDataSetChanged()
    }

    override fun getItemCount(): Int = groups.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GroupViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(android.R.layout.simple_list_item_1, parent, false) as TextView
        view.setTextColor(Color.WHITE)
        view.textSize = 18f
        view.setPadding(30, 30, 30, 30)
        if (isTvMode) {
            view.isFocusable = true
            view.isFocusableInTouchMode = false
            view.setBackgroundColor(Color.TRANSPARENT)
            view.setOnFocusChangeListener { _, hasFocus ->
                view.setBackgroundColor(
                    if (hasFocus) Color.parseColor("#888888") else Color.TRANSPARENT
                )
            }
        }
        return GroupViewHolder(view)
    }

    override fun onBindViewHolder(holder: GroupViewHolder, position: Int) {
        val group = groups[position]
        holder.textView.text = "\uD83D\uDCC1  $group"
        holder.textView.setOnClickListener { onGroupClick(group) }
    }

    class GroupViewHolder(val textView: TextView) : RecyclerView.ViewHolder(textView)
}
