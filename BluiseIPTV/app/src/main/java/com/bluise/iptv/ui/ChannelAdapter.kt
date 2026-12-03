package com.bluise.iptv.ui

import android.graphics.Color
import android.graphics.Typeface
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
    private val onChannelLongClick: (Channel) -> Unit
) : RecyclerView.Adapter<ChannelAdapter.ChannelViewHolder>() {

    private val items = ArrayList<Channel>()
    private val epgViewPool = RecyclerView.RecycledViewPool()
    private val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
    private val glideOptions = RequestOptions()
        .placeholder(android.R.drawable.ic_menu_gallery)
        .error(android.R.drawable.ic_menu_gallery)
        .diskCacheStrategy(DiskCacheStrategy.ALL)
        .override(120, 80)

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

    inner class ChannelViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val imgLogo: ImageView = itemView.findViewById(R.id.imgLogo)
        private val tvChannelName: TextView = itemView.findViewById(R.id.tvChannelName)
        private val tvProgramFallback: TextView = itemView.findViewById(R.id.tvProgramFallback)
        private val rvChannelEpg: RecyclerView = itemView.findViewById(R.id.rvChannelEpg)
        private val epgAdapter = EpgTimelineAdapter(timeFormat)

        init {
            rvChannelEpg.layoutManager =
                LinearLayoutManager(itemView.context, LinearLayoutManager.HORIZONTAL, false)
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
                itemView.setOnFocusChangeListener { _, hasFocus ->
                    itemView.setBackgroundColor(
                        if (hasFocus) Color.parseColor("#888888") else Color.TRANSPARENT
                    )
                }
            }
        }

        fun bind(channel: Channel) {
            tvChannelName.text = channel.name
            tvChannelName.setTextColor(Color.WHITE)

            if (!channel.logoUrl.isNullOrEmpty()) {
                Glide.with(itemView.context)
                    .load(channel.logoUrl)
                    .apply(glideOptions)
                    .into(imgLogo)
            } else {
                imgLogo.setImageResource(android.R.drawable.ic_menu_gallery)
            }

            val nowMs = System.currentTimeMillis()
            val programs = EpgManager.getCurrentAndUpcomingPrograms(
                channel.tvgId,
                channel.name,
                maxCount = 12,
                nowMs = nowMs
            )

            if (programs.isNotEmpty()) {
                tvProgramFallback.visibility = View.GONE
                rvChannelEpg.visibility = View.VISIBLE
                epgAdapter.submit(
                    newPrograms = programs,
                    nowMs = nowMs,
                    onCardClick = { onChannelClick(channel) },
                    onCardLongClick = { onChannelLongClick(channel) }
                )
                rvChannelEpg.scrollToPosition(0)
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
        private val timeFormat: SimpleDateFormat
    ) : RecyclerView.Adapter<EpgTimelineAdapter.EpgViewHolder>() {

        private val programs = ArrayList<EpgProgram>()
        private var nowMs: Long = 0L
        private var onCardClick: (() -> Unit)? = null
        private var onCardLongClick: (() -> Unit)? = null

        fun submit(
            newPrograms: List<EpgProgram>,
            nowMs: Long,
            onCardClick: () -> Unit,
            onCardLongClick: () -> Unit
        ) {
            programs.clear()
            programs.addAll(newPrograms)
            this.nowMs = nowMs
            this.onCardClick = onCardClick
            this.onCardLongClick = onCardLongClick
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
            val isLive = prog.startMs <= nowMs && (prog.endMs == 0L || nowMs < prog.endMs)
            val firstIsLive = programs.isNotEmpty() &&
                programs[0].startMs <= nowMs &&
                (programs[0].endMs == 0L || nowMs < programs[0].endMs)
            val isNext = (!firstIsLive && position == 0) || (firstIsLive && position == 1)

            holder.isLiveItem = isLive
            holder.tvTitle.text = prog.title
            holder.tvTitle.setTextColor(
                Color.parseColor(if (isLive) "#FFFFFF" else "#CCCCCC")
            )
            holder.tvTitle.setTypeface(null, if (isLive) Typeface.BOLD else Typeface.NORMAL)

            if (isLive) {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.MARQUEE
                holder.tvTitle.isSelected = true
            } else {
                holder.tvTitle.ellipsize = TextUtils.TruncateAt.END
                holder.tvTitle.isSelected = false
            }

            val sTime = timeFormat.format(Date(prog.startMs))
            val eTime = if (prog.endMs > 0L) timeFormat.format(Date(prog.endMs)) else ""
            holder.tvTime.text = if (eTime.isNotEmpty()) "$sTime - $eTime" else sTime
            holder.tvTime.setTextColor(
                Color.parseColor(if (isLive) "#AAAAAA" else "#888888")
            )

            holder.itemView.setBackgroundResource(R.drawable.bg_epg_card_upcoming)

            when {
                isLive -> {
                    holder.tvBadge.text = "LIVE"
                    holder.tvBadge.setTextColor(Color.parseColor("#FFC107"))
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_epg_badge_next)
                    holder.tvBadge.visibility = View.VISIBLE
                }
                isNext -> {
                    holder.tvBadge.text = "NEXT"
                    holder.tvBadge.setTextColor(Color.parseColor("#FFC107"))
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_epg_badge_next)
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

            holder.itemView.setOnClickListener { onCardClick?.invoke() }
            holder.itemView.setOnLongClickListener {
                onCardLongClick?.invoke()
                true
            }
        }

        override fun onViewAttachedToWindow(holder: EpgViewHolder) {
            super.onViewAttachedToWindow(holder)
            if (holder.isLiveItem) {
                holder.tvTitle.isSelected = false
                holder.tvTitle.isSelected = true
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
