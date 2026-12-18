package com.bluise.iptv.core

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import java.util.Locale

/**
 * Manages globally unique user-assigned remote channel numbers (1..9999) across all
 * playlists, persisted independently of dynamic stream URLs.
 */
object ChannelNumberStore {

    const val LEGACY_TARGET_PLAYLIST_NAME = "jio_remote"
    const val PREFS_CHANNEL_NUMBERS = "iptv_channel_numbers"
    const val MIN_CHANNEL_NUMBER = 1
    const val MAX_CHANNEL_NUMBER = 9999
    private const val COLOR_NUMBER_GOLD = 0xFFE0B84C.toInt()

    fun formatDisplayNumber(number: Int): String = number.toString().padStart(3, '0')

    fun formatChannelDisplayTitle(channelName: String, assignedNumber: Int?): String {
        if (assignedNumber == null || assignedNumber !in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
            return channelName
        }
        return "${formatDisplayNumber(assignedNumber)}  $channelName"
    }

    /**
     * Styles only the zero-padded channel number prefix in soft Gold/Amber while preserving
     * the TextView's existing size, boldness, and color for the channel name.
     */
    fun buildStyledChannelTitle(channelName: String, assignedNumber: Int?): CharSequence {
        if (assignedNumber == null || assignedNumber !in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
            return channelName
        }
        val padded = formatDisplayNumber(assignedNumber)
        return SpannableString("$padded  $channelName").apply {
            setSpan(
                ForegroundColorSpan(COLOR_NUMBER_GOLD),
                0,
                padded.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    fun buildChannelKey(channel: Channel, playlistName: String? = null): String {
        val cleanPlaylist = playlistName?.trim().orEmpty()
        val cleanTvgId = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val cleanName = channel.name.trim().lowercase(Locale.ROOT)
        return if (cleanPlaylist.isNotEmpty()) {
            "$cleanPlaylist|$cleanTvgId|$cleanName"
        } else {
            "$cleanTvgId|$cleanName"
        }
    }

    fun loadNumbers(context: Context): MutableMap<String, Int> {
        val prefs = context.getSharedPreferences(PREFS_CHANNEL_NUMBERS, Context.MODE_PRIVATE)
        val result = LinkedHashMap<String, Int>()
        for ((key, value) in prefs.all) {
            val number = (value as? Number)?.toInt() ?: continue
            if (number in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                result[key] = number
            }
        }
        return result
    }

    fun getNumber(
        channel: Channel,
        numbersMap: Map<String, Int>,
        playlistName: String? = null
    ): Int? {
        val cleanPlaylist = playlistName?.trim().orEmpty()
        val cleanName = channel.name.trim().lowercase(Locale.ROOT)

        if (cleanPlaylist.isNotEmpty()) {
            val exactScoped = numbersMap[buildChannelKey(channel, cleanPlaylist)]
            if (exactScoped != null && exactScoped in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                return exactScoped
            }
            val scopedNameOnly = numbersMap["$cleanPlaylist||$cleanName"]
            if (scopedNameOnly != null && scopedNameOnly in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                return scopedNameOnly
            }
        }

        if (cleanPlaylist.isEmpty() || cleanPlaylist == LEGACY_TARGET_PLAYLIST_NAME) {
            val legacyExact = numbersMap[buildChannelKey(channel, null)]
            if (legacyExact != null && legacyExact in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                return legacyExact
            }
            val legacyNameOnly = numbersMap["|$cleanName"]
            if (legacyNameOnly != null && legacyNameOnly in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                return legacyNameOnly
            }
        }

        return null
    }

    /**
     * Assigns [number] (1..9999) to [channel] inside [playlistName], clearing that number from
     * any previous owner across all playlists so every active number maps to at most one channel.
     */
    fun assignNumberInMap(
        numbersMap: MutableMap<String, Int>,
        channel: Channel,
        number: Int,
        playlistName: String? = null
    ): String? {
        require(number in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
            "Channel number must be between $MIN_CHANNEL_NUMBER and $MAX_CHANNEL_NUMBER"
        }
        val cleanPlaylist = playlistName?.trim().orEmpty()
        val cleanName = channel.name.trim().lowercase(Locale.ROOT)
        val targetKey = buildChannelKey(channel, cleanPlaylist.ifEmpty { null })

        var previousOwnerKey: String? = null
        val iterator = numbersMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value == number && entry.key != targetKey) {
                previousOwnerKey = entry.key
                iterator.remove()
            }
        }

        if (cleanPlaylist.isNotEmpty()) {
            val scopedFallback = "$cleanPlaylist||$cleanName"
            if (scopedFallback != targetKey) numbersMap.remove(scopedFallback)
            if (cleanPlaylist == LEGACY_TARGET_PLAYLIST_NAME) {
                numbersMap.remove(buildChannelKey(channel, null))
                numbersMap.remove("|$cleanName")
            }
        } else {
            val legacyFallback = "|$cleanName"
            if (legacyFallback != targetKey) numbersMap.remove(legacyFallback)
        }

        numbersMap[targetKey] = number
        return previousOwnerKey
    }

    fun clearNumberInMap(
        numbersMap: MutableMap<String, Int>,
        channel: Channel,
        playlistName: String? = null
    ): Boolean {
        val cleanPlaylist = playlistName?.trim().orEmpty()
        val cleanName = channel.name.trim().lowercase(Locale.ROOT)
        var removed = false

        if (cleanPlaylist.isNotEmpty()) {
            if (numbersMap.remove(buildChannelKey(channel, cleanPlaylist)) != null) removed = true
            if (numbersMap.remove("$cleanPlaylist||$cleanName") != null) removed = true
        }
        if (cleanPlaylist.isEmpty() || cleanPlaylist == LEGACY_TARGET_PLAYLIST_NAME) {
            if (numbersMap.remove(buildChannelKey(channel, null)) != null) removed = true
            if (numbersMap.remove("|$cleanName") != null) removed = true
        }
        return removed
    }

    fun assignNumber(
        context: Context,
        channel: Channel,
        number: Int,
        playlistName: String? = null
    ): String? {
        val map = loadNumbers(context)
        val replaced = assignNumberInMap(map, channel, number, playlistName)
        saveNumbers(context, map)
        return replaced
    }

    fun clearNumber(
        context: Context,
        channel: Channel,
        playlistName: String? = null
    ): Boolean {
        val map = loadNumbers(context)
        val removed = clearNumberInMap(map, channel, playlistName)
        if (removed) saveNumbers(context, map)
        return removed
    }

    private fun saveNumbers(context: Context, numbersMap: Map<String, Int>) {
        val editor = context.getSharedPreferences(PREFS_CHANNEL_NUMBERS, Context.MODE_PRIVATE).edit()
        editor.clear()
        for ((key, value) in numbersMap) {
            if (value in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
                editor.putInt(key, value)
            }
        }
        editor.apply()
    }

    fun findChannelByNumber(
        number: Int,
        channels: List<Channel>,
        numbersMap: Map<String, Int>,
        playlistName: String? = null
    ): Channel? {
        if (number !in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) return null
        return channels.firstOrNull { getNumber(it, numbersMap, playlistName) == number }
    }

    fun findChannelAcrossPlaylists(
        number: Int,
        orderedPlaylistNames: List<String>,
        playlistChannelsMap: Map<String, List<Channel>>,
        numbersMap: Map<String, Int>
    ): Pair<String, Channel>? {
        if (number !in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) return null
        for (playlistName in orderedPlaylistNames) {
            val list = playlistChannelsMap[playlistName] ?: continue
            val match = findChannelByNumber(number, list, numbersMap, playlistName)
            if (match != null) return playlistName to match
        }
        for ((playlistName, list) in playlistChannelsMap) {
            if (playlistName in orderedPlaylistNames) continue
            val match = findChannelByNumber(number, list, numbersMap, playlistName)
            if (match != null) return playlistName to match
        }
        return null
    }

    data class NumberedChannelEntry(
        val number: Int,
        val playlistName: String,
        val channel: Channel
    )

    /**
     * Collects all assigned numbered channels across every cached playlist in ascending number order
     * (covering the full 1..9999 range dynamically without any fixed upper cap).
     */
    fun collectAllNumberedChannels(
        orderedPlaylistNames: List<String>,
        playlistChannelsMap: Map<String, List<Channel>>,
        numbersMap: Map<String, Int>
    ): List<NumberedChannelEntry> {
        if (numbersMap.isEmpty() || playlistChannelsMap.isEmpty()) return emptyList()

        val seenNumbers = HashSet<Int>()
        val entries = ArrayList<NumberedChannelEntry>()

        fun scanPlaylist(playlistName: String, list: List<Channel>) {
            for (ch in list) {
                val num = getNumber(ch, numbersMap, playlistName) ?: continue
                if (seenNumbers.add(num)) {
                    entries.add(NumberedChannelEntry(num, playlistName, ch))
                }
            }
        }

        for (playlistName in orderedPlaylistNames) {
            val list = playlistChannelsMap[playlistName] ?: continue
            scanPlaylist(playlistName, list)
        }
        for ((playlistName, list) in playlistChannelsMap) {
            if (playlistName in orderedPlaylistNames) continue
            scanPlaylist(playlistName, list)
        }

        entries.sortBy { it.number }
        return entries
    }

    fun sortChannelsWithNumbersFirst(
        channels: List<Channel>,
        numbersMap: Map<String, Int>,
        playlistName: String? = null
    ): List<Channel> {
        if (channels.isEmpty() || numbersMap.isEmpty()) return channels.toList()

        val assigned = ArrayList<Pair<Int, Channel>>()
        val unassigned = ArrayList<Channel>()
        for (ch in channels) {
            val num = getNumber(ch, numbersMap, playlistName)
            if (num != null) {
                assigned.add(num to ch)
            } else {
                unassigned.add(ch)
            }
        }
        if (assigned.isEmpty()) return channels.toList()

        assigned.sortBy { it.first }
        val result = ArrayList<Channel>(channels.size)
        for ((_, ch) in assigned) result.add(ch)
        result.addAll(unassigned)
        return result
    }
}
