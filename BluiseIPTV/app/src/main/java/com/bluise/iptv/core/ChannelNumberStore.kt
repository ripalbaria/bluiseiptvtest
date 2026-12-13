package com.bluise.iptv.core

import android.content.Context
import java.util.Locale

/**
 * Manages user-assigned remote channel numbers exclusively for the exact case-sensitive
 * "jio_remote" playlist, persisted independently of dynamic stream URLs.
 */
object ChannelNumberStore {

    const val TARGET_PLAYLIST_NAME = "jio_remote"
    const val PREFS_CHANNEL_NUMBERS = "iptv_channel_numbers"
    const val MIN_CHANNEL_NUMBER = 1
    const val MAX_CHANNEL_NUMBER = 9999

    fun isTargetPlaylist(playlistName: String?): Boolean = playlistName == TARGET_PLAYLIST_NAME

    fun buildChannelKey(channel: Channel): String {
        val cleanTvgId = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val cleanName = channel.name.trim().lowercase(Locale.ROOT)
        return "$cleanTvgId|$cleanName"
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

    fun getNumber(channel: Channel, numbersMap: Map<String, Int>): Int? {
        val exact = numbersMap[buildChannelKey(channel)]
        if (exact != null && exact in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) return exact

        val nameOnlyKey = "|${channel.name.trim().lowercase(Locale.ROOT)}"
        val fallback = numbersMap[nameOnlyKey]
        return if (fallback != null && fallback in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
            fallback
        } else {
            null
        }
    }

    /**
     * Assigns [number] (1..9999) to [channel], clearing that number from any previous owner
     * so every active number maps to at most one channel. Returns the previously mapped key if
     * reassigned.
     */
    fun assignNumberInMap(
        numbersMap: MutableMap<String, Int>,
        channel: Channel,
        number: Int
    ): String? {
        require(number in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) {
            "Channel number must be between $MIN_CHANNEL_NUMBER and $MAX_CHANNEL_NUMBER"
        }
        val targetKey = buildChannelKey(channel)
        var previousOwnerKey: String? = null
        val iterator = numbersMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.value == number && entry.key != targetKey) {
                previousOwnerKey = entry.key
                iterator.remove()
            }
        }
        // Clean legacy empty-tvgId key if this channel now has a tvgId key
        val nameOnlyKey = "|${channel.name.trim().lowercase(Locale.ROOT)}"
        if (nameOnlyKey != targetKey) {
            numbersMap.remove(nameOnlyKey)
        }
        numbersMap[targetKey] = number
        return previousOwnerKey
    }

    fun clearNumberInMap(numbersMap: MutableMap<String, Int>, channel: Channel): Boolean {
        val removedPrimary = numbersMap.remove(buildChannelKey(channel)) != null
        val removedFallback = numbersMap.remove("|${channel.name.trim().lowercase(Locale.ROOT)}") != null
        return removedPrimary || removedFallback
    }

    fun assignNumber(context: Context, channel: Channel, number: Int): String? {
        val map = loadNumbers(context)
        val replaced = assignNumberInMap(map, channel, number)
        saveNumbers(context, map)
        return replaced
    }

    fun clearNumber(context: Context, channel: Channel): Boolean {
        val map = loadNumbers(context)
        val removed = clearNumberInMap(map, channel)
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
        numbersMap: Map<String, Int>
    ): Channel? {
        if (number !in MIN_CHANNEL_NUMBER..MAX_CHANNEL_NUMBER) return null
        return channels.firstOrNull { getNumber(it, numbersMap) == number }
    }

    fun sortChannelsWithNumbersFirst(
        channels: List<Channel>,
        numbersMap: Map<String, Int>
    ): List<Channel> {
        if (channels.isEmpty() || numbersMap.isEmpty()) return channels.toList()

        val assigned = ArrayList<Pair<Int, Channel>>()
        val unassigned = ArrayList<Channel>()
        for (ch in channels) {
            val num = getNumber(ch, numbersMap)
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
