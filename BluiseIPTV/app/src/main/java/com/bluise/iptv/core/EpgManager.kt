package com.bluise.iptv.core

import android.content.Context
import android.util.Log
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

data class EpgProgram(
    val title: String,
    val startMs: Long,
    val endMs: Long
)

data class EpgTimelineResult(
    val programs: List<EpgProgram>,
    val liveIndex: Int,
    val pastCount: Int
)

object EpgManager {
    private const val TAG = "EpgManagerFast"

    const val KEY_EPG_URL = "epg_url"
    const val KEY_EPG_URL_INITIALIZED = "epg_url_initialized"
    const val INITIAL_DEFAULT_EPG_URL =
        "https://sed.ripalbaria1981.workers.dev/Ripple/main/epg.xml.gz"

    private val epgData = HashMap<String, ArrayList<EpgProgram>>()

    // Fast dictionary: cleaned display-name -> EPG channel id
    private val searchIndex = HashMap<String, String>()

    // Cleaned XMLTV channel id -> canonical EPG channel id (for tvg-id fallback)
    private val idLookupIndex = HashMap<String, String>()

    // cleaned name -> resolved channel id (null = no match). Avoids repeated failed lookups.
    private val resolveCache = HashMap<String, String?>()

    // Background thread builds off-thread maps; swaps and reads are guarded by this lock.
    private val lock = Any()

    @Volatile var isEpgLoaded = false
    @Volatile private var isLoading = false
    @Volatile var lastEpgLoadTime = 0L
    @Volatile private var lastRemoteCheckTime = 0L
    @Volatile private var loadedUrl: String = ""

    private const val CACHE_EXPIRY_MS = 12 * 60 * 60 * 1000L
    private const val CHECK_COOLDOWN_MS = 5 * 60 * 1000L

    private const val META_PREFS = "epg_cache_meta"
    private const val KEY_ETAG = "epg_etag"
    private const val KEY_LAST_MODIFIED = "epg_last_modified"
    private const val KEY_CONTENT_LENGTH = "epg_content_length"
    private const val KEY_CACHED_URL = "epg_cached_url"
    private const val KEY_SCHEMA_VERSION = "epg_cache_schema_ver"
    private const val CACHE_SCHEMA_VERSION = 3

    private const val KEEP_PAST_MS = 7 * 24 * 60 * 60 * 1000L
    private const val KEEP_FUTURE_MS = 48 * 60 * 60 * 1000L

    private const val CACHE_FILE = "epg_cache_v3.bin"
    private const val CACHE_MAGIC = 0x45504733 // "EPG3"
    private const val MAX_COUNT = 5_000_000

    @Volatile
    var onEpgLoaded: (() -> Unit)? = null

    fun getConfiguredEpgUrl(context: Context): String {
        val prefs = context.applicationContext
            .getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_EPG_URL_INITIALIZED, false)) {
            prefs.edit()
                .putString(KEY_EPG_URL, INITIAL_DEFAULT_EPG_URL)
                .putBoolean(KEY_EPG_URL_INITIALIZED, true)
                .apply()
        }
        return prefs.getString(KEY_EPG_URL, "")?.trim().orEmpty()
    }

    fun saveConfiguredEpgUrlAndReload(context: Context, newUrl: String) {
        val appCtx = context.applicationContext
        val cleaned = newUrl.trim()
        val previous = getConfiguredEpgUrl(appCtx)

        appCtx.getSharedPreferences(PlayerEngine.PREFS_SETTINGS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_EPG_URL, cleaned)
            .putBoolean(KEY_EPG_URL_INITIALIZED, true)
            .apply()

        if (cleaned != previous || !isEpgLoaded) {
            clearCacheAndMemory(appCtx)
            onEpgLoaded?.invoke()
            if (cleaned.isNotEmpty()) {
                fetchEpgInBackground(appCtx, force = true)
            }
        }
    }

    fun clearCacheAndMemory(context: Context) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            epgData.clear()
            searchIndex.clear()
            idLookupIndex.clear()
            resolveCache.clear()
        }
        isEpgLoaded = false
        lastEpgLoadTime = 0L
        lastRemoteCheckTime = 0L
        loadedUrl = ""

        runCatching { File(appCtx.cacheDir, CACHE_FILE).delete() }
        runCatching { File(appCtx.cacheDir, "epg_cache_v2.bin").delete() }
        runCatching { File(appCtx.cacheDir, "epg_cache_v1.bin").delete() }
        appCtx.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
    }

    fun fetchEpgInBackground(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        val epgUrl = getConfiguredEpgUrl(appCtx)

        if (epgUrl.isBlank()) {
            if (isEpgLoaded || loadedUrl.isNotEmpty()) {
                clearCacheAndMemory(appCtx)
                onEpgLoaded?.invoke()
            }
            return
        }

        if (!epgUrl.startsWith("http://", ignoreCase = true) &&
            !epgUrl.startsWith("https://", ignoreCase = true)
        ) {
            Log.w(TAG, "Invalid EPG URL scheme: ${PlayerEngine.sanitizeUrlForLog(epgUrl)}")
            return
        }

        val now = System.currentTimeMillis()
        if (!force && isEpgLoaded && loadedUrl == epgUrl && (now - lastRemoteCheckTime < CHECK_COOLDOWN_MS)) {
            return
        }
        if (isLoading) return
        isLoading = true

        val cacheFile = File(appCtx.cacheDir, CACHE_FILE)
        val metaPrefs = appCtx.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)

        thread(name = "EpgLoader") {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            val t0 = System.currentTimeMillis()
            try {
                PlayerEngine.configureDohFromPrefs(appCtx)
                if (metaPrefs.getInt(KEY_SCHEMA_VERSION, 1) != CACHE_SCHEMA_VERSION) {
                    clearCacheAndMemory(appCtx)
                }
                val cachedUrl = metaPrefs.getString(KEY_CACHED_URL, "").orEmpty()

                if (cachedUrl.isNotEmpty() && cachedUrl != epgUrl) {
                    clearCacheAndMemory(appCtx)
                }

                if ((!isEpgLoaded || loadedUrl != epgUrl) && cachedUrl == epgUrl) {
                    if (loadFromDisk(cacheFile, epgUrl)) {
                        Log.d(TAG, "EPG disk cache loaded in ${System.currentTimeMillis() - t0} ms")
                    }
                }

                val savedEtag = if (cachedUrl == epgUrl) metaPrefs.getString(KEY_ETAG, "").orEmpty() else ""
                val savedLastMod = if (cachedUrl == epgUrl) metaPrefs.getString(KEY_LAST_MODIFIED, "").orEmpty() else ""
                val savedLength = if (cachedUrl == epgUrl) metaPrefs.getLong(KEY_CONTENT_LENGTH, -1L) else -1L

                val requestBuilder = Request.Builder()
                    .url(epgUrl)
                    .header("Cache-Control", "no-cache")

                if (isEpgLoaded && loadedUrl == epgUrl) {
                    if (savedEtag.isNotEmpty()) {
                        requestBuilder.header("If-None-Match", savedEtag)
                    }
                    if (savedLastMod.isNotEmpty()) {
                        requestBuilder.header("If-Modified-Since", savedLastMod)
                    }
                }

                PlayerEngine.okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                    lastRemoteCheckTime = System.currentTimeMillis()

                    if (response.code == 304 && isEpgLoaded && loadedUrl == epgUrl) {
                        Log.d(TAG, "EPG already up-to-date (304 Not Modified)")
                        return@use
                    }

                    if (!response.isSuccessful) {
                        Log.e(TAG, "EPG HTTP error: ${response.code}")
                        return@use
                    }

                    val remoteEtag = response.header("ETag")?.trim().orEmpty()
                    val remoteLastMod = response.header("Last-Modified")?.trim().orEmpty()
                    val remoteLength = response.header("Content-Length")?.toLongOrNull() ?: -1L

                    if (!force && isEpgLoaded && loadedUrl == epgUrl) {
                        val isSameFile = when {
                            remoteEtag.isNotEmpty() && savedEtag.isNotEmpty() ->
                                remoteEtag == savedEtag
                            remoteLastMod.isNotEmpty() && savedLastMod.isNotEmpty() ->
                                remoteLastMod == savedLastMod
                            remoteLength > 0L && savedLength > 0L ->
                                remoteLength == savedLength && (System.currentTimeMillis() - lastEpgLoadTime < CACHE_EXPIRY_MS)
                            else ->
                                (System.currentTimeMillis() - lastEpgLoadTime < CACHE_EXPIRY_MS)
                        }

                        if (isSameFile) {
                            Log.d(TAG, "EPG unchanged on server, skipping download")
                            return@use
                        }
                    }

                    Log.d(TAG, "Downloading EPG from ${PlayerEngine.sanitizeUrlForLog(epgUrl)} ...")
                    val body = response.body ?: return@use

                    val contentType = response.header("Content-Type", "") ?: ""
                    val isGzip = epgUrl.contains(".gz", ignoreCase = true) ||
                        response.request.url.toString().contains(".gz", ignoreCase = true) ||
                        contentType.contains("gzip", ignoreCase = true)

                    val stream: InputStream = if (isGzip) {
                        GZIPInputStream(body.byteStream(), 64 * 1024)
                    } else {
                        BufferedInputStream(body.byteStream(), 64 * 1024)
                    }

                    val targetEpg = HashMap<String, ArrayList<EpgProgram>>()
                    val targetIndex = HashMap<String, String>()
                    val kept = parseXmltvStream(stream, System.currentTimeMillis(), targetEpg, targetIndex)
                    val loadedAt = System.currentTimeMillis()

                    // Verify configured URL did not change while downloading
                    if (getConfiguredEpgUrl(appCtx) != epgUrl) {
                        Log.d(TAG, "EPG URL changed mid-download, discarding stale result")
                        return@use
                    }

                    synchronized(lock) {
                        epgData.clear()
                        epgData.putAll(targetEpg)
                        searchIndex.clear()
                        searchIndex.putAll(targetIndex)
                        rebuildIdLookupIndexLocked()
                        resolveCache.clear()
                        lastEpgLoadTime = loadedAt
                        loadedUrl = epgUrl
                        isEpgLoaded = true
                    }

                    Log.d(TAG, "EPG updated: $kept programmes in ${loadedAt - t0} ms")
                    onEpgLoaded?.invoke()

                    saveToDisk(cacheFile, targetIndex, targetEpg, loadedAt)
                    metaPrefs.edit()
                        .putString(KEY_CACHED_URL, epgUrl)
                        .putString(KEY_ETAG, remoteEtag)
                        .putString(KEY_LAST_MODIFIED, remoteLastMod)
                        .putLong(KEY_CONTENT_LENGTH, remoteLength)
                        .putInt(KEY_SCHEMA_VERSION, CACHE_SCHEMA_VERSION)
                        .apply()
                }
            } catch (e: Exception) {
                Log.e(TAG, "EPG Error: ${e.message}")
            } finally {
                isLoading = false
            }
        }
    }

    private fun loadFromDisk(file: File, expectedUrl: String): Boolean {
        if (!file.exists()) return false
        return try {
            DataInputStream(BufferedInputStream(FileInputStream(file), 64 * 1024)).use { input ->
                if (input.readInt() != CACHE_MAGIC) throw IOException("bad magic")
                val savedAt = input.readLong()
                val minEnd = System.currentTimeMillis() - KEEP_PAST_MS

                val idxCount = input.readInt()
                if (idxCount < 0 || idxCount > MAX_COUNT) throw IOException("bad index count")
                val idx = HashMap<String, String>(idxCount * 2)
                repeat(idxCount) {
                    val key = input.readUTF()
                    val id = input.readUTF()
                    idx[key] = id
                }

                val chCount = input.readInt()
                if (chCount < 0 || chCount > MAX_COUNT) throw IOException("bad channel count")
                val epg = HashMap<String, ArrayList<EpgProgram>>(chCount * 2)
                val titlePool = HashMap<String, String>(4096)
                repeat(chCount) {
                    val id = input.readUTF()
                    val n = input.readInt()
                    if (n < 0 || n > MAX_COUNT) throw IOException("bad programme count")
                    val list = ArrayList<EpgProgram>(n)
                    repeat(n) {
                        val rawTitle = input.readUTF()
                        val s = input.readLong()
                        val e = input.readLong()
                        if (e == 0L || e >= minEnd) {
                            val title = titlePool.getOrPut(rawTitle) { rawTitle }
                            list.add(EpgProgram(title, s, e))
                        }
                    }
                    if (list.isNotEmpty()) {
                        sortProgramList(list)
                        epg[id] = list
                    }
                }

                synchronized(lock) {
                    epgData.clear()
                    epgData.putAll(epg)
                    searchIndex.clear()
                    searchIndex.putAll(idx)
                    rebuildIdLookupIndexLocked()
                    resolveCache.clear()
                    lastEpgLoadTime = savedAt
                    loadedUrl = expectedUrl
                    isEpgLoaded = true
                }
            }
            onEpgLoaded?.invoke()
            true
        } catch (e: Exception) {
            Log.e(TAG, "EPG cache read failed: ${e.message}")
            file.delete()
            false
        }
    }

    private fun saveToDisk(
        file: File,
        indexSnapshot: Map<String, String>,
        epgSnapshot: Map<String, List<EpgProgram>>,
        savedAtMs: Long
    ) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            DataOutputStream(BufferedOutputStream(FileOutputStream(tmp), 64 * 1024)).use { out ->
                out.writeInt(CACHE_MAGIC)
                out.writeLong(savedAtMs)

                out.writeInt(indexSnapshot.size)
                for ((key, id) in indexSnapshot) {
                    out.writeUTF(key)
                    out.writeUTF(id)
                }

                out.writeInt(epgSnapshot.size)
                for ((id, list) in epgSnapshot) {
                    out.writeUTF(id)
                    out.writeInt(list.size)
                    for (p in list) {
                        out.writeUTF(p.title.take(300))
                        out.writeLong(p.startMs)
                        out.writeLong(p.endMs)
                    }
                }
            }
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (e: Exception) {
            Log.e(TAG, "EPG cache write failed: ${e.message}")
            tmp.delete()
        }
    }

    internal fun cleanName(name: String): String {
        val sb = StringBuilder(name.length)
        for (c in name) {
            if ((c in 'a'..'z') || (c in '0'..'9')) sb.append(c)
            else if (c in 'A'..'Z') sb.append(c + 32)
        }
        return sb.toString()
    }

    // Format: "20261023183000 +0530". Defaults to IST (+0530) if offset is omitted.
    internal fun parseTime(s: String?): Long {
        if (s == null || s.length < 14) return 0L
        return try {
            val year = num(s, 0, 4)
            val month = num(s, 4, 2)
            val day = num(s, 6, 2)
            val hour = num(s, 8, 2)
            val minute = num(s, 10, 2)
            val second = num(s, 12, 2)

            var offsetMin = 330
            var i = 14
            while (i < s.length && s[i] == ' ') i++
            if (i + 5 <= s.length && (s[i] == '+' || s[i] == '-')) {
                val sign = if (s[i] == '-') -1 else 1
                offsetMin = sign * (num(s, i + 1, 2) * 60 + num(s, i + 3, 2))
            }

            val days = daysFromCivil(year, month, day)
            ((((days * 24 + hour) * 60 + minute) * 60 + second) - offsetMin * 60L) * 1000L
        } catch (e: Exception) {
            0L
        }
    }

    private fun num(s: String, start: Int, len: Int): Int {
        var r = 0
        for (i in start until start + len) {
            val d = s[i] - '0'
            if (d < 0 || d > 9) throw NumberFormatException()
            r = r * 10 + d
        }
        return r
    }

    private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    private fun sortProgramList(list: ArrayList<EpgProgram>) {
        if (list.size > 1) {
            list.sortWith(compareBy<EpgProgram> { it.startMs }.thenBy { it.endMs })
        }
    }

    internal fun parseXmltvStream(
        inputStream: InputStream,
        nowMs: Long,
        targetEpg: HashMap<String, ArrayList<EpgProgram>>,
        targetIndex: HashMap<String, String>,
        customParser: XmlPullParser? = null
    ): Int {
        val parser = customParser ?: XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = false
        }.newPullParser()
        parser.setInput(inputStream, null)

        val minEnd = nowMs - KEEP_PAST_MS
        val maxStart = nowMs + KEEP_FUTURE_MS
        val titlePool = HashMap<String, String>(4096)
        var kept = 0

        var eventType = parser.eventType
        var currentChannelId = ""
        var currentTitle = ""
        var startMs = 0L
        var endMs = 0L
        var insideProgramme = false
        var insideChannel = false
        var skipProgramme = false

        while (eventType != XmlPullParser.END_DOCUMENT) {
            val tagName = parser.name ?: ""
            when (eventType) {
                XmlPullParser.START_TAG -> {
                    if (tagName.equals("channel", ignoreCase = true)) {
                        insideChannel = true
                        currentChannelId = parser.getAttributeValue(null, "id") ?: ""
                    } else if (insideChannel && tagName.equals("display-name", ignoreCase = true)) {
                        val dName = parser.nextText()
                        if (currentChannelId.isNotEmpty() && dName.isNotEmpty()) {
                            val key = cleanName(dName)
                            if (key.isNotEmpty()) {
                                targetIndex[key] = currentChannelId
                            }
                        }
                    } else if (tagName.equals("programme", ignoreCase = true)) {
                        insideProgramme = true
                        currentChannelId = parser.getAttributeValue(null, "channel") ?: ""
                        startMs = parseTime(parser.getAttributeValue(null, "start"))
                        endMs = parseTime(parser.getAttributeValue(null, "stop"))
                        currentTitle = ""
                        skipProgramme = (endMs != 0L && endMs < minEnd) || startMs > maxStart
                    } else if (insideProgramme && !skipProgramme && tagName.equals("title", ignoreCase = true)) {
                        currentTitle = parser.nextText()
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (tagName.equals("channel", ignoreCase = true)) {
                        insideChannel = false
                    } else if (tagName.equals("programme", ignoreCase = true)) {
                        if (!skipProgramme && currentChannelId.isNotEmpty() && currentTitle.isNotEmpty() && startMs > 0L) {
                            val cleanTitle = currentTitle.trim()
                            val pooledTitle = titlePool.getOrPut(cleanTitle) { cleanTitle }
                            targetEpg.getOrPut(currentChannelId) { ArrayList() }
                                .add(EpgProgram(pooledTitle, startMs, endMs))
                            kept++
                        }
                        insideProgramme = false
                    }
                }
            }
            eventType = parser.next()
        }

        // Ensure chronological order for binary search and horizontal timeline rendering
        targetEpg.values.forEach { sortProgramList(it) }
        return kept
    }

    internal fun setDataForTesting(
        epg: Map<String, List<EpgProgram>>,
        index: Map<String, String>
    ) {
        synchronized(lock) {
            epgData.clear()
            epg.forEach { (id, list) ->
                val copy = ArrayList(list)
                sortProgramList(copy)
                epgData[id] = copy
            }
            searchIndex.clear()
            searchIndex.putAll(index)
            rebuildIdLookupIndexLocked()
            resolveCache.clear()
            isEpgLoaded = true
        }
    }

    // Must be called inside synchronized(lock)
    private fun rebuildIdLookupIndexLocked() {
        idLookupIndex.clear()
        for (id in epgData.keys) {
            val cleanId = cleanName(id)
            if (cleanId.isNotEmpty() && !idLookupIndex.containsKey(cleanId)) {
                idLookupIndex[cleanId] = id
            }
        }
    }

    // Must be called inside synchronized(lock)
    private fun resolveChannelIdLocked(tvgId: String?, channelName: String): String? {
        val trimmedTvgId = tvgId?.trim()
        if (!trimmedTvgId.isNullOrEmpty()) {
            if (epgData.containsKey(trimmedTvgId)) return trimmedTvgId
            val cleanTvg = cleanName(trimmedTvgId)
            if (cleanTvg.isNotEmpty()) {
                idLookupIndex[cleanTvg]?.let { if (epgData.containsKey(it)) return it }
                searchIndex[cleanTvg]?.let { if (epgData.containsKey(it)) return it }
            }
        }

        val clean = cleanName(channelName)
        if (clean.isEmpty()) return null
        if (resolveCache.containsKey(clean)) return resolveCache[clean]

        val resolved = searchIndex[clean]?.takeIf { epgData.containsKey(it) }
        if (resolved != null || isEpgLoaded) resolveCache[clean] = resolved
        return resolved
    }

    internal fun findLiveProgramIndex(programs: List<EpgProgram>, nowMs: Long): Int {
        if (programs.isEmpty()) return -1
        var lo = 0
        var hi = programs.size - 1
        var candidate = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val p = programs[mid]
            if (p.startMs <= nowMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (candidate != -1) {
            val p = programs[candidate]
            if (p.endMs == 0L || nowMs < p.endMs) {
                return candidate
            }
        }
        return -1
    }

    private fun findFirstUpcomingIndex(programs: List<EpgProgram>, nowMs: Long): Int {
        var lo = 0
        var hi = programs.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (programs[mid].startMs > nowMs) {
                ans = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        return ans
    }

    fun getCurrentProgram(
        tvgId: String?,
        channelName: String,
        nowMs: Long = System.currentTimeMillis()
    ): EpgProgram? {
        return synchronized(lock) {
            val programs = resolveChannelIdLocked(tvgId, channelName)?.let { epgData[it] } ?: return null
            val idx = findLiveProgramIndex(programs, nowMs)
            if (idx != -1) programs[idx] else null
        }
    }

    fun getCurrentAndNextProgram(
        tvgId: String?,
        channelName: String,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<EpgProgram?, EpgProgram?> {
        return synchronized(lock) {
            val programs = resolveChannelIdLocked(tvgId, channelName)?.let { epgData[it] }
                ?: return Pair(null, null)
            val liveIdx = findLiveProgramIndex(programs, nowMs)
            if (liveIdx != -1) {
                Pair(programs[liveIdx], programs.getOrNull(liveIdx + 1))
            } else {
                val nextIdx = findFirstUpcomingIndex(programs, nowMs)
                Pair(null, if (nextIdx != -1) programs[nextIdx] else null)
            }
        }
    }

    /**
     * Returns current live program (if any) followed by upcoming sorted shows for horizontal scrolling.
     */
    fun getCurrentAndUpcomingPrograms(
        tvgId: String?,
        channelName: String,
        maxCount: Int = 10,
        nowMs: Long = System.currentTimeMillis()
    ): List<EpgProgram> {
        if (maxCount <= 0) return emptyList()
        return synchronized(lock) {
            val programs = resolveChannelIdLocked(tvgId, channelName)?.let { epgData[it] }
                ?: return emptyList()
            val liveIdx = findLiveProgramIndex(programs, nowMs)
            val startIdx = if (liveIdx != -1) liveIdx else findFirstUpcomingIndex(programs, nowMs)
            if (startIdx == -1) return emptyList()

            val endExclusive = (startIdx + maxCount).coerceAtMost(programs.size)
            val result = ArrayList<EpgProgram>(endExclusive - startIdx)
            for (i in startIdx until endExclusive) {
                result.add(programs[i])
            }
            result
        }
    }

    /**
     * Returns past ended programmes within [catchupDays] followed by current LIVE + upcoming shows.
     * [EpgTimelineResult.liveIndex] marks the index of the LIVE (or first upcoming) card.
     */
    fun getTimelineWithCatchup(
        tvgId: String?,
        channelName: String,
        catchupDays: Int,
        maxUpcoming: Int = 12,
        nowMs: Long = System.currentTimeMillis()
    ): EpgTimelineResult {
        if (maxUpcoming <= 0 && catchupDays <= 0) {
            return EpgTimelineResult(emptyList(), liveIndex = -1, pastCount = 0)
        }
        return synchronized(lock) {
            val programs = resolveChannelIdLocked(tvgId, channelName)?.let { epgData[it] }
                ?: return EpgTimelineResult(emptyList(), liveIndex = -1, pastCount = 0)

            val liveIdx = findLiveProgramIndex(programs, nowMs)
            val upcomingStartIdx = if (liveIdx != -1) liveIdx else findFirstUpcomingIndex(programs, nowMs)
            val pastBoundaryIdx = if (upcomingStartIdx != -1) upcomingStartIdx else programs.size

            val pastList = if (catchupDays > 0 && pastBoundaryIdx > 0) {
                val minPastMs = nowMs - catchupDays.toLong() * 24L * 60L * 60L * 1000L
                val past = ArrayList<EpgProgram>()
                for (i in 0 until pastBoundaryIdx) {
                    val p = programs[i]
                    if (p.endMs > p.startMs && p.endMs >= minPastMs && p.endMs <= nowMs) {
                        past.add(p)
                    }
                }
                past
            } else {
                emptyList()
            }

            val futureCount = if (upcomingStartIdx != -1 && maxUpcoming > 0) {
                (upcomingStartIdx + maxUpcoming).coerceAtMost(programs.size) - upcomingStartIdx
            } else {
                0
            }

            val combined = ArrayList<EpgProgram>(pastList.size + futureCount)
            combined.addAll(pastList)
            if (futureCount > 0) {
                for (i in upcomingStartIdx until (upcomingStartIdx + futureCount)) {
                    combined.add(programs[i])
                }
            }

            val anchorIdx = if (futureCount > 0) pastList.size else -1
            EpgTimelineResult(
                programs = combined,
                liveIndex = anchorIdx,
                pastCount = pastList.size
            )
        }
    }
}
