package com.bluise.iptv.core

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.mkv.MatroskaExtractor

@OptIn(UnstableApi::class)
class PlayerEngine {

    companion object {

        private const val TAG = "PlayerEngine"

        private const val DEFAULT_USER_AGENT =
            "ExoPlayerLib/1.11.1 (Linux; Android) AndroidXMedia3/1.11.1"

        private const val PROBE_TIMEOUT_SEC = 12L
        private const val PROBE_CACHE_TTL_MS = 3 * 60 * 1000L
        private const val DOH_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_DOH_CACHE_SIZE = 256
        private const val UTC_CLOCK_CACHE_TTL_MS = 5 * 60 * 1000L
        private const val UTC_TIMING_HOST = "time.akamai.com"
        private const val UTC_PREWARM_TIMEOUT_SEC = 4L
        private const val LIVE_TARGET_OFFSET_MS = 40_000L
        private const val LIVE_MAX_OFFSET_MS = 50_000L

        /**
         * Cookie conflict rule (same cookie name M3U me bhi ho aur server ne bhi bheji ho):
         *  false -> server ki refreshed cookie jeetegi (same playback session ki). Long streams ke liye best.
         *  true  -> M3U ki cookie hamesha jeetegi (purane code jaisa behavior).
         */
        private const val STATIC_COOKIE_WINS = false

        const val PREFS_SETTINGS = "iptv_settings"
        const val PREFS_AUDIO_SYNC = "iptv_audio_sync"
        const val KEY_DOH_MODE = "doh_mode"
        const val DOH_OFF = 0
        const val DOH_CLOUDFLARE = 1
        const val DOH_GOOGLE = 2
        const val DOH_ADGUARD = 3

        private const val MAX_AUDIO_SYNC_MS = 2000L
        private const val MIME_DIRECT_UNKNOWN = "__DIRECT__"
        private const val MAX_PROBED_CACHE_SIZE = 500

        private val mainHandler = Handler(Looper.getMainLooper())
        private val playbackGeneration = AtomicInteger(0)

        internal data class ProbeCacheEntry(
            val finalUrl: String,
            val mimeType: String?,
            val isLive: Boolean,
            val cachedAtMs: Long
        )

        private val probedMimeCache =
            object : LinkedHashMap<String, ProbeCacheEntry>(256, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, ProbeCacheEntry>?
                ): Boolean = size > MAX_PROBED_CACHE_SIZE
            }

        internal fun getCachedProbeResult(
            url: String,
            nowMs: Long = System.currentTimeMillis()
        ): ProbeCacheEntry? = synchronized(probedMimeCache) {
            val entry = probedMimeCache[url] ?: return@synchronized null
            if (nowMs - entry.cachedAtMs > PROBE_CACHE_TTL_MS) {
                probedMimeCache.remove(url)
                return@synchronized null
            }
            entry
        }

        internal fun putCachedProbeResult(
            originalUrl: String,
            finalUrl: String,
            mimeType: String?,
            isLive: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ) {
            synchronized(probedMimeCache) {
                probedMimeCache[originalUrl] = ProbeCacheEntry(
                    finalUrl = finalUrl,
                    mimeType = mimeType,
                    isLive = isLive,
                    cachedAtMs = nowMs
                )
            }
        }

        internal fun getCachedProbeMime(url: String): String? =
            getCachedProbeResult(url)?.let { it.mimeType ?: MIME_DIRECT_UNKNOWN }

        internal fun putCachedProbeMime(url: String, mimeType: String?) {
            putCachedProbeResult(
                originalUrl = url,
                finalUrl = url,
                mimeType = mimeType,
                isLive = inferIsLiveStream(url, mimeType, null)
            )
        }

        internal fun clearProbeCache() {
            synchronized(probedMimeCache) { probedMimeCache.clear() }
        }

        internal fun resolveCachedMimeType(cachedValue: String): String? =
            if (cachedValue == MIME_DIRECT_UNKNOWN) null else cachedValue

        @Volatile
        private var activeProbeCall: Call? = null

        @Volatile
        private var audioSyncOffsetMs: Long = 0L

        @Volatile
        private var activeSyncSink: SyncAudioSink? = null

        // ---------------- Cookies ----------------

        /**
         * Ek playback session ka cookie container.
         * Har playChannel() par naya banta hai, isliye ek channel ki cookie (jaise Akamai __hdnea__,
         * jiska acl channel-specific hota hai) doosre channel tak kabhi nahi pahunchti.
         * Probe + playback + DRM license request, sab ek hi jar share karte hain.
         */
        private class ChannelCookieJar : CookieJar {
            private val store = CopyOnWriteArrayList<Cookie>()

            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                val now = System.currentTimeMillis()
                synchronized(store) {
                    store.removeAll { it.expiresAt <= now }
                    cookies.forEach { incoming ->
                        val isValidTime = incoming.expiresAt > now
                        val isAkamaiPoison = incoming.name.equals("hdntl", ignoreCase = true) &&
                            incoming.value.equals("expired", ignoreCase = true)
                        if (isValidTime && !isAkamaiPoison) {
                            store.removeAll {
                                it.name == incoming.name &&
                                    it.domain == incoming.domain &&
                                    it.path == incoming.path
                            }
                            store.add(incoming)
                        }
                    }
                }
            }

            // matches() domain, path aur secure rules check karta hai
            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val now = System.currentTimeMillis()
                return store.filter { it.expiresAt > now && it.matches(url) }
            }
        }

        // Global jar: sirf un hisson ke liye jo PlayerEngine.okHttpClient direct use karte hain.
        // Channel playback isko use NAHI karta (har playback ka apna ChannelCookieJar hota hai).
        private val cookieJar: CookieJar = ChannelCookieJar()

        private val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 15
        }

        private val bootstrapDnsClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .dns(Dns.SYSTEM)
                .build()
        }

        private data class DnsCacheEntry(
            val addresses: List<InetAddress>,
            val cachedAtMs: Long
        )

        private val dohCacheLock = Any()
        private val dohCache = object : LinkedHashMap<String, DnsCacheEntry>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, DnsCacheEntry>?
            ): Boolean = size > MAX_DOH_CACHE_SIZE
        }

        internal fun getCachedDohResult(
            mode: Int,
            hostname: String,
            nowMs: Long = System.currentTimeMillis()
        ): List<InetAddress>? {
            val normalized = hostname.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return null
            val key = "$mode|$normalized"
            return synchronized(dohCacheLock) {
                val entry = dohCache[key] ?: return@synchronized null
                if (nowMs - entry.cachedAtMs > DOH_CACHE_TTL_MS) {
                    dohCache.remove(key)
                    return@synchronized null
                }
                entry.addresses
            }
        }

        internal fun putCachedDohResult(
            mode: Int,
            hostname: String,
            addresses: List<InetAddress>,
            nowMs: Long = System.currentTimeMillis()
        ) {
            if (addresses.isEmpty()) return
            val normalized = hostname.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return
            val key = "$mode|$normalized"
            synchronized(dohCacheLock) {
                dohCache[key] = DnsCacheEntry(addresses.toList(), nowMs)
            }
        }

        internal fun clearDohCache() {
            synchronized(dohCacheLock) { dohCache.clear() }
        }

        /**
         * Dynamic DNS-over-HTTPS resolver with 5-minute in-memory cache and safe fallback
         * to system DNS for LAN/offline hosts.
         */
        private object DynamicDns : Dns {
            @Volatile var mode: Int = DOH_OFF
                private set
            @Volatile private var doh: DnsOverHttps? = null

            fun configure(newMode: Int) {
                if (newMode == mode && (newMode == DOH_OFF || doh != null)) return
                mode = newMode
                doh = buildDohResolver(newMode)
                clearDohCache()
            }

            override fun lookup(hostname: String): List<InetAddress> {
                val activeMode = mode
                val activeDoh = doh ?: return Dns.SYSTEM.lookup(hostname)
                if (isLocalOrIpHost(hostname)) {
                    return Dns.SYSTEM.lookup(hostname)
                }
                getCachedDohResult(activeMode, hostname)?.let { cached ->
                    return cached
                }
                return try {
                    val resolved = activeDoh.lookup(hostname)
                    if (resolved.isNotEmpty()) {
                        if (mode == activeMode) {
                            putCachedDohResult(activeMode, hostname, resolved)
                        }
                        resolved
                    } else {
                        Dns.SYSTEM.lookup(hostname)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "DoH lookup failed for $hostname (${e.message}), falling back to system DNS")
                    Dns.SYSTEM.lookup(hostname)
                }
            }
        }

        internal fun isLocalOrIpHost(hostname: String): Boolean {
            val h = hostname.trim().lowercase(Locale.ROOT)
            if (h.isEmpty() || h == "localhost" || h.endsWith(".local") || !h.contains('.')) {
                return true
            }
            if (h.contains(':')) return true // IPv6 literal
            val parts = h.split('.')
            if (parts.size == 4 && parts.all { p -> p.toIntOrNull()?.let { it in 0..255 } == true }) {
                return true // IPv4 literal
            }
            return false
        }

        internal fun buildDohResolver(mode: Int): DnsOverHttps? {
            val (url, bootstrapIps) = when (mode) {
                DOH_CLOUDFLARE -> "https://cloudflare-dns.com/dns-query" to listOf("1.1.1.1", "1.0.0.1")
                DOH_GOOGLE -> "https://dns.google/dns-query" to listOf("8.8.8.8", "8.8.4.4")
                DOH_ADGUARD -> "https://dns.adguard-dns.com/dns-query" to listOf("94.140.14.14", "94.140.15.15")
                else -> return null
            }
            return runCatching {
                val hosts = bootstrapIps.map { InetAddress.getByName(it) }
                DnsOverHttps.Builder()
                    .client(bootstrapDnsClient)
                    .url(url.toHttpUrl())
                    .bootstrapDnsHosts(hosts)
                    .includeIPv6(false)
                    .build()
            }.onFailure { e ->
                Log.e(TAG, "Failed to initialize DoH mode=$mode: ${e.message}")
            }.getOrNull()
        }

        fun configureDoh(mode: Int) {
            DynamicDns.configure(mode)
        }

        fun configureDohFromPrefs(context: Context) {
            val mode = context.applicationContext
                .getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                .getInt(KEY_DOH_MODE, DOH_OFF)
            configureDoh(mode)
        }

        fun getActiveDohMode(): Int = DynamicDns.mode

        val okHttpClient: OkHttpClient = OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(15, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(DynamicDns)
            .cookieJar(cookieJar)
            .build()

        private val loadErrorPolicy = DefaultLoadErrorHandlingPolicy(3)

        // ---------------- UTC Timing Cache (eliminates per-zap time.akamai.com/?iso RTT) ----------------

        private val ISO_8601_PATTERN = Regex(
            "^(\\d{4})-(\\d{2})-(\\d{2})[Tt ](\\d{2}):(\\d{2}):(\\d{2})(?:[.,](\\d{1,9}))?\\s*(Z|z|[+-]\\d{2}:?\\d{2})?\\z"
        )
        private val UTC_TEXT_MEDIA_TYPE = "text/plain; charset=utf-8".toMediaType()

        private data class UtcClockAnchor(val offsetMs: Long, val syncedAtElapsedMs: Long)

        @Volatile
        private var utcClockAnchor: UtcClockAnchor? = null

        @Volatile
        private var utcPrewarmStarted: Boolean = false

        internal fun isUtcTimingRequest(url: HttpUrl): Boolean =
            url.host.equals(UTC_TIMING_HOST, ignoreCase = true) &&
                url.query?.contains("iso", ignoreCase = true) == true

        internal fun parseIso8601UtcMs(raw: String?): Long? {
            val text = raw?.trim()
                ?.trimStart('\uFEFF')
                ?.trim()
                ?.lineSequence()
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isEmpty()) return null
            val match = ISO_8601_PATTERN.matchEntire(text) ?: return null
            val g = match.groupValues
            val datePrefix = "${g[1]}-${g[2]}-${g[3]}T${g[4]}:${g[5]}:${g[6]}"
            val baseMs = try {
                val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
                format.isLenient = false
                format.timeZone = TimeZone.getTimeZone("UTC")
                format.parse(datePrefix)?.time
            } catch (_: Exception) {
                null
            } ?: return null

            val fractionMs = g[7].takeIf { it.isNotEmpty() }
                ?.let { (it + "000").substring(0, 3).toLongOrNull() } ?: 0L
            val tz = g[8]
            val tzOffsetMs = if (tz.isEmpty() || tz.equals("Z", ignoreCase = true)) {
                0L
            } else {
                val sign = if (tz[0] == '-') -1L else 1L
                val digits = tz.substring(1).replace(":", "")
                if (digits.length != 4) return null
                val hours = digits.substring(0, 2).toLongOrNull() ?: return null
                val minutes = digits.substring(2, 4).toLongOrNull() ?: return null
                sign * (hours * 60L + minutes) * 60_000L
            }
            return baseMs + fractionMs - tzOffsetMs
        }

        internal fun formatIso8601Utc(epochMs: Long): String {
            val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date(epochMs))
        }

        internal fun getCachedUtcIso(elapsedNowMs: Long = SystemClock.elapsedRealtime()): String? {
            val anchor = utcClockAnchor ?: return null
            if (elapsedNowMs < anchor.syncedAtElapsedMs ||
                (elapsedNowMs - anchor.syncedAtElapsedMs) > UTC_CLOCK_CACHE_TTL_MS
            ) {
                return null
            }
            return formatIso8601Utc(elapsedNowMs + anchor.offsetMs)
        }

        internal fun recordUtcIsoSample(
            body: String?,
            elapsedNowMs: Long = SystemClock.elapsedRealtime()
        ): Boolean {
            val serverMs = parseIso8601UtcMs(body) ?: return false
            utcClockAnchor = UtcClockAnchor(offsetMs = serverMs - elapsedNowMs, syncedAtElapsedMs = elapsedNowMs)
            return true
        }

        internal fun clearUtcClockCache() {
            utcClockAnchor = null
            utcPrewarmStarted = false
        }

        private val utcTimingInterceptor = Interceptor { chain ->
            val request = chain.request()
            if (!isUtcTimingRequest(request.url)) {
                return@Interceptor chain.proceed(request)
            }
            val cachedIso = getCachedUtcIso()
            if (cachedIso != null) {
                return@Interceptor Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Cache-Control", "no-store")
                    .body(cachedIso.toResponseBody(UTC_TEXT_MEDIA_TYPE))
                    .build()
            }
            val response = chain.proceed(request)
            if (response.isSuccessful) {
                runCatching {
                    val sample = response.peekBody(128).string()
                    recordUtcIsoSample(sample)
                }
            }
            response
        }

        fun prewarmUtcClock() {
            if (getCachedUtcIso() != null || utcPrewarmStarted) return
            utcPrewarmStarted = true
            val request = Request.Builder()
                .url("https://$UTC_TIMING_HOST/?iso")
                .build()
            okHttpClient.newBuilder()
                .callTimeout(UTC_PREWARM_TIMEOUT_SEC, TimeUnit.SECONDS)
                .build()
                .newCall(request)
                .enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        utcPrewarmStarted = false
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            if (res.isSuccessful) {
                                val recorded = runCatching {
                                    recordUtcIsoSample(res.peekBody(128).string())
                                }.getOrDefault(false)
                                if (!recorded) utcPrewarmStarted = false
                            } else {
                                utcPrewarmStarted = false
                            }
                        }
                    }
                })
        }

        private val sharedExtractorsFactory: ExtractorsFactory by lazy {
            val baseExtractorsFactory = DefaultExtractorsFactory()
                .setConstantBitrateSeekingEnabled(true)
                .setConstantBitrateSeekingAlwaysEnabled(true)
                .setTsExtractorFlags(
                    DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                        DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
                )

            object : ExtractorsFactory {
                override fun createExtractors(): Array<Extractor> {
                    return baseExtractorsFactory.createExtractors().map {
                        if (it is MatroskaExtractor) VlcMkvExtractor(it) else it
                    }.toTypedArray()
                }

                override fun createExtractors(
                    uri: Uri,
                    responseHeaders: MutableMap<String, MutableList<String>>
                ): Array<Extractor> {
                    return baseExtractorsFactory.createExtractors(uri, responseHeaders).map {
                        if (it is MatroskaExtractor) VlcMkvExtractor(it) else it
                    }.toTypedArray()
                }
            }
        }

        // ---------------- Channel client (headers har hop par, 302 redirect ke baad bhi) ----------------

        /**
         * Network interceptor har hop par chalta hai, isliye 302 redirect ke baad wali request
         * par bhi channel headers dobara lagte hain (Authorization jaisa header cross-host
         * redirect me OkHttp khud hata deta hai).
         *
         * Cookie: is playback ka apna `jar` use hota hai (global nahi), aur Cookie header
         * M3U cookie + jar cookie ka merge hota hai (rule: STATIC_COOKIE_WINS).
         */
        private fun buildChannelClient(
            headers: Map<String, String>,
            jar: CookieJar,
            callTimeoutSec: Long = 0L,
            forceHttp1: Boolean = false
        ): OkHttpClient {
            val builder = okHttpClient.newBuilder()
                .cookieJar(jar)
                .addInterceptor(utcTimingInterceptor)
            if (forceHttp1) builder.protocols(listOf(Protocol.HTTP_1_1))
            if (callTimeoutSec > 0) builder.callTimeout(callTimeoutSec, TimeUnit.SECONDS)

            return builder.addNetworkInterceptor { chain ->
                val request = chain.request()
                val requestBuilder = request.newBuilder()
                headers.forEach { (key, value) ->
                    when {
                        key.equals("Host", ignoreCase = true) -> Unit
                        key.equals("Cookie", ignoreCase = true) ->
                            requestBuilder.header("Cookie", mergeCookieHeaders(value, request.header("Cookie")))
                        else -> requestBuilder.header(key, value)
                    }
                }
                chain.proceed(requestBuilder.build())
            }.build()
        }

        // M3U (static) cookie + is session ke jar ki cookie merge. Conflict rule: STATIC_COOKIE_WINS.
        private fun mergeCookieHeaders(staticCookie: String, jarCookie: String?): String {
            if (jarCookie.isNullOrBlank() || jarCookie == staticCookie) return staticCookie
            val merged = LinkedHashMap<String, String>()
            // Baad wali list same name par pehli ko overwrite karti hai
            val ordered = if (STATIC_COOKIE_WINS) listOf(jarCookie, staticCookie)
            else listOf(staticCookie, jarCookie)
            ordered.forEach { raw ->
                raw.split(";").forEach { part ->
                    val pair = part.trim()
                    val idx = pair.indexOf('=')
                    if (idx > 0) {
                        merged[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
                    }
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        // ---------------- Audio Sync ----------------

        private class SyncAudioSink(delegate: AudioSink) : ForwardingAudioSink(delegate) {
            @Volatile
            private var sinkListener: AudioSink.Listener? = null
            @Volatile
            private var pendingDiscontinuity = false

            fun notifyOffsetChanged() {
                pendingDiscontinuity = true
            }

            override fun setListener(listener: AudioSink.Listener) {
                sinkListener = listener
                super.setListener(listener)
            }

            override fun handleBuffer(
                buffer: ByteBuffer,
                presentationTimeUs: Long,
                encodedAccessUnitCount: Int
            ): Boolean {
                if (pendingDiscontinuity) {
                    pendingDiscontinuity = false
                    sinkListener?.onPositionDiscontinuity()
                }
                return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            }

            override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
                val rawUs = super.getCurrentPositionUs(sourceEnded)
                if (rawUs == AudioSink.CURRENT_POSITION_NOT_SET || rawUs == C.TIME_END_OF_SOURCE) {
                    return rawUs
                }
                val offsetUs = audioSyncOffsetMs * 1000L
                return (rawUs + offsetUs).coerceAtLeast(0L)
            }
        }

        fun setAudioSyncOffsetMs(offsetMs: Long) {
            val clamped = offsetMs.coerceIn(-MAX_AUDIO_SYNC_MS, MAX_AUDIO_SYNC_MS)
            if (audioSyncOffsetMs != clamped) {
                audioSyncOffsetMs = clamped
                activeSyncSink?.notifyOffsetChanged()
            }
        }

        fun getAudioSyncOffsetMs(): Long = audioSyncOffsetMs

        internal fun buildAudioSyncKey(channel: Channel): String {
            val cleanTvgId = channel.tvgId?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val cleanName = channel.name.trim().lowercase(Locale.ROOT)
            return if (cleanTvgId.isNotEmpty() || cleanName.isNotEmpty()) {
                "sync|$cleanTvgId|$cleanName"
            } else {
                "sync|url|${channel.url.substringBefore('?').trim()}"
            }
        }

        fun getChannelAudioSyncMs(context: Context, channel: Channel): Long {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS_AUDIO_SYNC, Context.MODE_PRIVATE)
            val key = buildAudioSyncKey(channel)
            if (!prefs.contains(key)) return 0L
            val offset = try {
                prefs.getLong(key, 0L)
            } catch (_: ClassCastException) {
                when (val rawValue = prefs.all[key]) {
                    is Number -> rawValue.toLong()
                    is String -> rawValue.toLongOrNull() ?: 0L
                    else -> 0L
                }
            }
            return offset.coerceIn(-MAX_AUDIO_SYNC_MS, MAX_AUDIO_SYNC_MS)
        }

        fun setChannelAudioSyncMs(context: Context, channel: Channel, offsetMs: Long): Long {
            val clamped = offsetMs.coerceIn(-MAX_AUDIO_SYNC_MS, MAX_AUDIO_SYNC_MS)
            setAudioSyncOffsetMs(clamped)
            val editor = context.applicationContext
                .getSharedPreferences(PREFS_AUDIO_SYNC, Context.MODE_PRIVATE)
                .edit()
            val key = buildAudioSyncKey(channel)
            if (clamped == 0L) editor.remove(key) else editor.putLong(key, clamped)
            editor.apply()
            return clamped
        }

        // ---------------- Player ----------------

        internal fun prioritizeHardwareDecoders(decoders: List<MediaCodecInfo>): List<MediaCodecInfo> {
            if (decoders.size <= 1) return decoders
            return decoders.sortedBy { info ->
                when {
                    info.softwareOnly -> 2
                    info.hardwareAccelerated -> 0
                    else -> 1
                }
            }
        }

        private val hardwareFirstCodecSelector = object : MediaCodecSelector {
            override fun getDecoderInfos(
                mimeType: String,
                requiresSecureDecoder: Boolean,
                requiresTunnelingDecoder: Boolean
            ): List<MediaCodecInfo> {
                val decoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                    mimeType,
                    requiresSecureDecoder,
                    requiresTunnelingDecoder
                )
                return prioritizeHardwareDecoders(decoders)
            }
        }

        fun createPlayer(context: Context): ExoPlayer {
            configureDohFromPrefs(context)

            val renderersFactory = object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioOutputPlaybackParams: Boolean
                ): AudioSink? {
                    val delegate = super.buildAudioSink(
                        context,
                        enableFloatOutput,
                        enableAudioOutputPlaybackParams
                    ) ?: return null
                    return SyncAudioSink(delegate).also { activeSyncSink = it }
                }
            }
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
                .setMediaCodecSelector(hardwareFirstCodecSelector)
                .setEnableDecoderFallback(true)
                .forceEnableMediaCodecAsynchronousQueueing()

            val trackSelector = DefaultTrackSelector(context).apply {
                parameters = DefaultTrackSelector.Parameters.Builder(context)
                    .setTunnelingEnabled(false)
                    .setViewportSizeToPhysicalDisplaySize(context, true)
                    .build()
            }

            val loadControl = DefaultLoadControl.Builder()
                .setAllocator(DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE))
                .setBufferDurationsMs(15_000, 45_000, 500, 1_500)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()

            val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
                .setResetOnNetworkTypeChange(true)
                .build()

            return ExoPlayer.Builder(context)
                .setRenderersFactory(renderersFactory)
                .setTrackSelector(trackSelector)
                .setLoadControl(loadControl)
                .setBandwidthMeter(bandwidthMeter)
                .build()
                .apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(C.USAGE_MEDIA)
                            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(),
                        true
                    )
                    setHandleAudioBecomingNoisy(true)
                }
        }

        /**
         * App / player band karte waqt call karein (e.g. onDestroy jab isFinishing ho).
         * Active probe cancel karta hai aur pending callbacks hatata hai.
         */
        fun release() {
            playbackGeneration.incrementAndGet()
            activeProbeCall?.cancel()
            activeProbeCall = null
            activeSyncSink = null
            audioSyncOffsetMs = 0L
            mainHandler.removeCallbacksAndMessages(null)
        }

        fun playChannel(
            context: Context,
            player: ExoPlayer,
            channel: Channel,
            forceStaticVod: Boolean = false,
            syncChannel: Channel = channel
        ) {
            configureDohFromPrefs(context)
            activeProbeCall?.cancel()
            activeProbeCall = null
            mainHandler.removeCallbacksAndMessages(null)
            setAudioSyncOffsetMs(getChannelAudioSyncMs(context, syncChannel))
            val currentGeneration = playbackGeneration.incrementAndGet()

            val streamUrl = channel.url.trim()
            if (streamUrl.isEmpty()) return

            launchPlayback(context, player, channel, streamUrl, forceStaticVod, currentGeneration)
        }

        internal fun sanitizeUrlForLog(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) return ""
            return runCatching {
                val uri = URI(trimmed)
                val scheme = uri.scheme
                val host = uri.host
                if (!scheme.isNullOrBlank() && !host.isNullOrBlank()) {
                    val portPart = if (uri.port != -1) ":${uri.port}" else ""
                    val pathPart = uri.rawPath.orEmpty()
                    "$scheme://$host$portPart$pathPart"
                } else {
                    stripUrlSecretsFallback(trimmed)
                }
            }.getOrElse { stripUrlSecretsFallback(trimmed) }
        }

        private fun stripUrlSecretsFallback(rawUrl: String): String {
            val noQueryOrFrag = rawUrl.substringBefore('?').substringBefore('#')
            val schemeIdx = noQueryOrFrag.indexOf("://")
            if (schemeIdx == -1) return noQueryOrFrag
            val afterScheme = schemeIdx + 3
            val slashIdx = noQueryOrFrag.indexOf('/', afterScheme)
            val atIdx = noQueryOrFrag.indexOf('@', afterScheme)
            return if (atIdx != -1 && (slashIdx == -1 || atIdx < slashIdx)) {
                noQueryOrFrag.substring(0, afterScheme) + noQueryOrFrag.substring(atIdx + 1)
            } else {
                noQueryOrFrag
            }
        }

        private fun launchPlayback(
            context: Context,
            player: ExoPlayer,
            channel: Channel,
            streamUrl: String,
            forceStaticVod: Boolean,
            generation: Int
        ) {
            val headers = buildHeaders(channel)
            val userAgent = headers["User-Agent"] ?: DEFAULT_USER_AGENT
            val knownMimeType = inferMimeType(streamUrl) ?: channel.mimeTypeHint

            // Is playback ka apna cookie jar: probe + playback + DRM teeno share karenge
            val jar = ChannelCookieJar()

            Log.d(TAG, "PLAY url=${sanitizeUrlForLog(streamUrl)} hasCookie=${headers.containsKey("Cookie")}")

            if (knownMimeType != null || isDirectStreamOrMacPortal(streamUrl)) {
                val isLive = if (forceStaticVod) false else inferIsLiveStream(streamUrl, knownMimeType, null)
                startPlayback(context, player, channel, headers, userAgent, streamUrl, knownMimeType, isLive, jar, generation)
            } else {
                val cachedProbe = if (forceStaticVod) null else getCachedProbeResult(streamUrl)
                if (cachedProbe != null) {
                    startPlayback(
                        context = context,
                        player = player,
                        channel = channel,
                        headers = headers,
                        userAgent = userAgent,
                        streamUrl = cachedProbe.finalUrl,
                        forcedMimeType = cachedProbe.mimeType,
                        isLiveStream = cachedProbe.isLive,
                        jar = jar,
                        generation = generation
                    )
                } else {
                    player.stop()
                    player.clearMediaItems()
                    probeAndPlay(
                        context = context,
                        player = player,
                        channel = channel,
                        headers = headers,
                        userAgent = userAgent,
                        url = streamUrl,
                        forceStaticVod = forceStaticVod,
                        jar = jar,
                        generation = generation,
                        useRangeProbe = !headers.keys.any { it.equals("Range", ignoreCase = true) }
                    )
                }
            }
        }

        private fun probeAndPlay(
            context: Context,
            player: ExoPlayer,
            channel: Channel,
            headers: Map<String, String>,
            userAgent: String,
            url: String,
            forceStaticVod: Boolean,
            jar: ChannelCookieJar,
            generation: Int,
            useRangeProbe: Boolean
        ) {
            val requestBuilder = Request.Builder().url(url)
            headers.forEach { (key, value) -> requestBuilder.header(key, value) }
            if (useRangeProbe) {
                requestBuilder.header("Range", "bytes=0-2047")
            }
            requestBuilder.header("Accept-Encoding", "identity")

            // Probe me bhi redirect par headers jaane chahiye + chhota timeout taaki zap slow na ho
            val call = buildChannelClient(headers, jar, PROBE_TIMEOUT_SEC).newCall(requestBuilder.build())
            activeProbeCall = call

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (generation != playbackGeneration.get()) return
                    Log.w(TAG, "Probe failed for ${sanitizeUrlForLog(url)}: ${e.message}")
                    val isLive = if (forceStaticVod) false else inferIsLiveStream(url, null, null)
                    mainHandler.post {
                        if (generation == playbackGeneration.get()) {
                            startPlayback(context, player, channel, headers, userAgent, url, null, isLive, jar, generation)
                        }
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        if (generation != playbackGeneration.get()) return

                        if (useRangeProbe && (res.code == 416 || res.code == 400 || res.code == 405 || res.code == 501)) {
                            probeAndPlay(
                                context = context,
                                player = player,
                                channel = channel,
                                headers = headers,
                                userAgent = userAgent,
                                url = url,
                                forceStaticVod = forceStaticVod,
                                jar = jar,
                                generation = generation,
                                useRangeProbe = false
                            )
                            return
                        }

                        val probeResult = detectUrlAndMimeFromResponse(url, res)
                        val resolvedIsLive = if (forceStaticVod) false else probeResult.isLive
                        Log.d(
                            TAG,
                            "[VOD_DIAG] probe code=${res.code} proto=${res.protocol} ct=${res.header("Content-Type")} " +
                                "cl=${res.header("Content-Length")} cr=${res.header("Content-Range")} " +
                                "ar=${res.header("Accept-Ranges")} disp=${res.header("Content-Disposition")} " +
                                "mime=${probeResult.mimeType} isLive=$resolvedIsLive url=${sanitizeUrlForLog(probeResult.url)}"
                        )
                        if (!forceStaticVod && res.isSuccessful && probeResult.cacheable) {
                            putCachedProbeResult(
                                originalUrl = url,
                                finalUrl = probeResult.url,
                                mimeType = probeResult.mimeType,
                                isLive = resolvedIsLive
                            )
                        }

                        mainHandler.post {
                            if (generation == playbackGeneration.get()) {
                                startPlayback(
                                    context,
                                    player,
                                    channel,
                                    headers,
                                    userAgent,
                                    probeResult.url,
                                    probeResult.mimeType,
                                    resolvedIsLive,
                                    jar,
                                    generation
                                )
                            }
                        }
                    }
                }
            })
        }

        internal data class ProbeResult(
            val url: String,
            val mimeType: String?,
            val isLive: Boolean,
            val cacheable: Boolean
        )

        private fun detectUrlAndMimeFromResponse(originalUrl: String, response: Response): ProbeResult {
            val finalUrl = response.request.url.toString()
            val contentType = response.header("Content-Type", "")?.lowercase(Locale.ROOT).orEmpty()
            val contentDisposition = response.header("Content-Disposition", "").orEmpty()
            val contentLength = response.header("Content-Length")?.trim()?.toLongOrNull() ?: -1L
            val contentRange = response.header("Content-Range", "").orEmpty()
            val acceptRanges = response.header("Accept-Ranges", "").orEmpty()

            when {
                contentType.contains("application/dash+xml") ->
                    return ProbeResult(finalUrl, MimeTypes.APPLICATION_MPD, inferIsLiveStream(finalUrl, MimeTypes.APPLICATION_MPD, null), cacheable = true)
                contentType.contains("mpegurl") || contentType.contains("m3u8") ->
                    return ProbeResult(finalUrl, MimeTypes.APPLICATION_M3U8, inferIsLiveStream(finalUrl, MimeTypes.APPLICATION_M3U8, null), cacheable = true)
                contentType.contains("video/") || contentType.contains("audio/") ||
                    contentType.contains("application/octet-stream") -> {
                    val isLive = inferIsLiveFromHttpHeaders(
                        finalUrl = finalUrl,
                        contentType = contentType,
                        contentDisposition = contentDisposition,
                        contentLength = contentLength,
                        contentRange = contentRange,
                        acceptRanges = acceptRanges
                    )
                    return ProbeResult(finalUrl, null, isLive, cacheable = true)
                }
            }

            inferMimeType(finalUrl)?.let { mime ->
                return ProbeResult(finalUrl, mime, inferIsLiveStream(finalUrl, mime, null), cacheable = true)
            }

            val peekedText = runCatching {
                response.peekBody(1024).string().trim()
            }.getOrDefault("")

            return when {
                peekedText.startsWith("#EXTM3U") ->
                    ProbeResult(finalUrl, MimeTypes.APPLICATION_M3U8, inferIsLiveStream(finalUrl, MimeTypes.APPLICATION_M3U8, peekedText), cacheable = true)
                peekedText.contains("<MPD") ->
                    ProbeResult(finalUrl, MimeTypes.APPLICATION_MPD, inferIsLiveStream(finalUrl, MimeTypes.APPLICATION_MPD, peekedText), cacheable = true)
                peekedText.startsWith("http://", ignoreCase = true) ||
                    peekedText.startsWith("https://", ignoreCase = true) -> {
                    val targetUrl = peekedText.lineSequence().first().trim()
                    val mime = inferMimeType(targetUrl)
                    ProbeResult(targetUrl, mime, inferIsLiveStream(targetUrl, mime, null), cacheable = false)
                }
                else -> ProbeResult(finalUrl, null, inferIsLiveStream(finalUrl, null, peekedText), cacheable = false)
            }
        }

        private fun startPlayback(
            context: Context,
            player: ExoPlayer,
            channel: Channel,
            headers: Map<String, String>,
            userAgent: String,
            streamUrl: String,
            forcedMimeType: String?,
            isLiveStream: Boolean,
            jar: ChannelCookieJar,
            generation: Int
        ) {
            if (generation != playbackGeneration.get()) return

            val useHttp1 = !isLiveStream && forcedMimeType == null
            Log.d(
                TAG,
                "[VOD_DIAG] start url=${sanitizeUrlForLog(streamUrl)} mime=$forcedMimeType isLive=$isLiveStream http1=$useHttp1"
            )
            // Har hop (302 redirect ke baad bhi) par headers lagte hain, aur cookie isi session ke jar se
            val channelClient = buildChannelClient(headers, jar, forceHttp1 = useHttp1)

            val httpDataSourceFactory = OkHttpDataSource.Factory(channelClient)
                .setUserAgent(userAgent)
                .setDefaultRequestProperties(headers)

            val mediaSourceFactory = DefaultMediaSourceFactory(context, sharedExtractorsFactory)
                .setDataSourceFactory(httpDataSourceFactory)
                .setLoadErrorHandlingPolicy(loadErrorPolicy)

            val drmSessionManager = buildDrmSessionManager(channel, httpDataSourceFactory, headers)
            if (drmSessionManager != null) {
                mediaSourceFactory.setDrmSessionManagerProvider { drmSessionManager }
            }

            val mediaItemBuilder = buildMediaItemBuilder(streamUrl, forcedMimeType, isLiveStream)

            player.setMediaSource(mediaSourceFactory.createMediaSource(mediaItemBuilder.build()))
            player.playWhenReady = true
            player.prepare()

            if (!isLiveStream) {
                val diagRunnable = object : Runnable {
                    override fun run() {
                        if (generation != playbackGeneration.get()) return
                        val state = player.playbackState
                        Log.d(
                            TAG,
                            "[VOD_DIAG] pos=${player.currentPosition}ms bufPos=${player.bufferedPosition}ms " +
                                "totalBuf=${player.totalBufferedDuration}ms state=$state " +
                                "playWhenReady=${player.playWhenReady} isPlaying=${player.isPlaying}"
                        )
                        if (state != Player.STATE_ENDED && state != Player.STATE_IDLE) {
                            mainHandler.postDelayed(this, 2_000L)
                        }
                    }
                }
                mainHandler.postDelayed(diagRunnable, 2_000L)
            }
        }

        internal fun buildMediaItemBuilder(
            streamUrl: String,
            forcedMimeType: String?,
            isLiveStream: Boolean
        ): MediaItem.Builder {
            val builder = MediaItem.Builder().setUri(streamUrl)
            if (isLiveStream) {
                builder.setLiveConfiguration(
                    MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(LIVE_TARGET_OFFSET_MS)
                        .setMaxOffsetMs(LIVE_MAX_OFFSET_MS)
                        .setMinPlaybackSpeed(1f)
                        .setMaxPlaybackSpeed(1f)
                        .build()
                )
            }
            forcedMimeType?.let { builder.setMimeType(it) }
            return builder
        }

        private val VOD_CONTAINER_EXTENSIONS = listOf(
            ".mp4", ".mkv", ".avi", ".mov", ".webm", ".m4v", ".flv", ".3gp", ".mp3", ".aac", ".m4a"
        )

        private val VOD_CONTAINER_MIME_TYPES = listOf(
            "video/x-matroska",
            "video/matroska",
            "video/mp4",
            "application/mp4",
            "video/webm",
            "video/quicktime",
            "video/x-msvideo",
            "video/x-flv",
            "video/x-ms-wmv",
            "video/3gpp",
            "video/ogg",
            "audio/mpeg",
            "audio/mp4",
            "audio/aac"
        )

        internal fun inferIsLiveFromHttpHeaders(
            finalUrl: String,
            contentType: String?,
            contentDisposition: String?,
            contentLength: Long,
            contentRange: String?,
            acceptRanges: String?
        ): Boolean {
            if (!inferIsLiveStream(finalUrl, null, null)) return false

            val lowerDisposition = contentDisposition?.lowercase(Locale.ROOT).orEmpty()
            if (VOD_CONTAINER_EXTENSIONS.any { ext ->
                    lowerDisposition.contains("$ext\"") ||
                        lowerDisposition.contains("$ext'") ||
                        lowerDisposition.endsWith(ext)
                }
            ) {
                return false
            }

            val lowerType = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (VOD_CONTAINER_MIME_TYPES.any { lowerType == it }) {
                return false
            }

            val hasContentRange = !contentRange.isNullOrBlank()
            val rangeTotalBytes = contentRange
                ?.substringAfter('/', "")
                ?.trim()
                ?.toLongOrNull()
                ?: -1L
            val hasFiniteSize = if (hasContentRange) {
                rangeTotalBytes > 0L
            } else {
                contentLength > 0L
            }
            val supportsRanges = acceptRanges?.contains("bytes", ignoreCase = true) == true ||
                rangeTotalBytes > 0L

            if (hasFiniteSize && supportsRanges && lowerType != "video/mp2t") {
                return false
            }

            return true
        }

        internal fun inferIsLiveStream(
            url: String,
            mimeType: String?,
            peekedManifest: String?
        ): Boolean {
            val pathOnly = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
            val isVodContainer = VOD_CONTAINER_EXTENSIONS.any { pathOnly.endsWith(it) }
            if (isVodContainer) return false

            if (!peekedManifest.isNullOrBlank()) {
                if (peekedManifest.contains("#EXT-X-ENDLIST", ignoreCase = true) ||
                    peekedManifest.contains("#EXT-X-PLAYLIST-TYPE:VOD", ignoreCase = true)
                ) {
                    return false
                }
                if (mimeType == MimeTypes.APPLICATION_MPD || peekedManifest.contains("<MPD", ignoreCase = true)) {
                    if (peekedManifest.contains("type=\"static\"", ignoreCase = true) ||
                        peekedManifest.contains("type='static'", ignoreCase = true)
                    ) {
                        return false
                    }
                    if (peekedManifest.contains("type=\"dynamic\"", ignoreCase = true) ||
                        peekedManifest.contains("type='dynamic'", ignoreCase = true)
                    ) {
                        return true
                    }
                }
            }

            // Live containers and adaptive streams default to live when not marked VOD/static
            return true
        }

                private class VlcMkvExtractor(private val delegate: MatroskaExtractor) : Extractor {
            @Volatile private var fileLength: Long = C.LENGTH_UNSET.toLong()
            @Volatile private var mkvDurationUs: Long = C.TIME_UNSET
            private var usingFallbackSeekMap = false
            private var pendingClusterSync = false
            private var targetSeekTimeUs: Long = 0L
            private var seekAttempts = 0

            override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

            override fun init(output: ExtractorOutput) {
                delegate.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int) = output.track(id, type)
                    override fun endTracks() = output.endTracks()

                    override fun seekMap(seekMap: SeekMap) {
                        val dur = seekMap.durationUs
                        mkvDurationUs = dur
                        Log.d(
                            TAG,
                            "[VOD_DIAG] mkv seekMap isSeekable=${seekMap.isSeekable} durUs=$dur fileLen=$fileLength"
                        )
                        if (!seekMap.isSeekable && dur != C.TIME_UNSET && dur > 0) {
                            usingFallbackSeekMap = true
                            Log.d(TAG, "[VOD_DIAG] mkv usingFallbackSeekMap=true")
                            output.seekMap(object : SeekMap {
                                override fun isSeekable(): Boolean = fileLength > 0
                                override fun getDurationUs(): Long = mkvDurationUs
                                override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                                    val len = fileLength
                                    val totalUs = mkvDurationUs
                                    if (len <= 0L || totalUs <= 0L || timeUs <= 0L) {
                                        return SeekMap.SeekPoints(SeekPoint.START)
                                    }
                                    val ratio = (timeUs.toDouble() / totalUs.toDouble()).coerceIn(0.0, 0.995)
                                    val byteOffset = (ratio * len).toLong().coerceAtLeast(4096L)
                                    return SeekMap.SeekPoints(SeekPoint(timeUs, byteOffset))
                                }
                            })
                        } else {
                            output.seekMap(seekMap)
                        }
                    }
                })
            }

            override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
                if (input.length != C.LENGTH_UNSET.toLong() && input.length > 0) {
                    fileLength = input.length
                }

                if (pendingClusterSync) {
                    val clusterTimeUs = syncToNextClusterAndReadTime(input)
                    if (clusterTimeUs != C.TIME_UNSET && mkvDurationUs > 0 && fileLength > 0 && seekAttempts < 4) {
                        val bytesPerUs = fileLength.toDouble() / mkvDurationUs.toDouble()
                        // Agar hum target time se piche hain, toh thoda aage jump karein taaki turant play ho
                        if (clusterTimeUs < targetSeekTimeUs - 2_000_000L ||
                            clusterTimeUs > targetSeekTimeUs + 25_000_000L
                        ) {
                            val diffUs = (targetSeekTimeUs - clusterTimeUs) + 3_000_000L
                            val newPos = (input.position + (diffUs * bytesPerUs).toLong())
                                .coerceIn(4096L, fileLength - 65536L)
                            seekAttempts++
                            Log.d(
                                TAG,
                                "[VOD_DIAG] mkv fallback RESULT_SEEK attempt=$seekAttempts clusterTimeUs=$clusterTimeUs targetUs=$targetSeekTimeUs newPos=$newPos"
                            )
                            delegate.seek(newPos, targetSeekTimeUs)
                            seekPosition.position = newPos
                            return Extractor.RESULT_SEEK
                        }
                    }
                    pendingClusterSync = false
                }

                return delegate.read(input, seekPosition)
            }

            override fun seek(position: Long, timeUs: Long) {
                Log.d(TAG, "[VOD_DIAG] mkv seek pos=$position timeUs=$timeUs fallback=$usingFallbackSeekMap")
                targetSeekTimeUs = timeUs
                seekAttempts = 0
                pendingClusterSync = usingFallbackSeekMap && position > 0L
                delegate.seek(position, timeUs)
            }

            override fun release() = delegate.release()

            // 🔥 FIX: peekFully use kiya hai taaki network se pura 4KB block aaye aur Cluster miss na ho
            private fun syncToNextClusterAndReadTime(input: ExtractorInput): Long {
                val chunkSize = 4096
                val overlap = 64
                val step = chunkSize - overlap
                val buf = ByteArray(chunkSize)
                var remainingScan = 4 * 1024 * 1024 // Max 4MB scan

                while (remainingScan > 0) {
                    input.resetPeekPosition()
                    val ok = try {
                        input.peekFully(buf, 0, chunkSize, true)
                    } catch (e: Exception) {
                        false
                    }
                    if (!ok) return C.TIME_UNSET

                    for (i in 0..step) {
                        if (buf[i] == 0x1F.toByte() &&
                            buf[i + 1] == 0x43.toByte() &&
                            buf[i + 2] == 0xB6.toByte() &&
                            buf[i + 3] == 0x75.toByte()
                        ) {
                            val clusterTimeUs = parseClusterTimeUs(buf, i, chunkSize)
                            if (clusterTimeUs != C.TIME_UNSET) {
                                input.resetPeekPosition()
                                if (i > 0) input.skipFully(i)
                                input.resetPeekPosition()
                                return clusterTimeUs
                            }
                        }
                    }

                    input.resetPeekPosition()
                    try {
                        input.skipFully(step)
                    } catch (e: Exception) {
                        return C.TIME_UNSET
                    }
                    remainingScan -= step
                }
                return C.TIME_UNSET
            }

            // 🔥 FIX: 0xBF (CRC-32) aur 0xEC (Void) support add kiya hai jo har MKV Cluster ke shuru me hota hai
            private fun parseClusterTimeUs(buf: ByteArray, clusterIdx: Int, limit: Int): Long {
                var pos = clusterIdx + 4
                if (pos >= limit) return C.TIME_UNSET
                val sizeLen = getVintLength(buf[pos].toInt() and 0xFF)
                if (sizeLen <= 0 || pos + sizeLen >= limit) return C.TIME_UNSET
                pos += sizeLen

                var checks = 0
                while (pos + 2 < limit && checks < 6) {
                    val elemId = buf[pos].toInt() and 0xFF
                    pos++
                    val lenByte = buf[pos].toInt() and 0xFF
                    val vintLen = getVintLength(lenByte)
                    if (vintLen <= 0 || pos + vintLen > limit) return C.TIME_UNSET
                    val dataLen = readVintValue(buf, pos, vintLen).toInt()
                    pos += vintLen

                    if (elemId == 0xE7) { // ID_TIMECODE (Cluster Timestamp)
                        if (dataLen in 1..8 && pos + dataLen <= limit) {
                            var tc = 0L
                            for (k in 0 until dataLen) {
                                tc = (tc shl 8) or (buf[pos + k].toLong() and 0xFFL)
                            }
                            return tc * 1000L
                        }
                        return C.TIME_UNSET
                    } else if (elemId == 0xBF || elemId == 0xEC || elemId == 0xAB || elemId == 0xA7) {
                        // 0xBF = CRC-32, 0xEC = Void, 0xAB = PrevSize, 0xA7 = Position
                        if (dataLen < 0 || dataLen > 256 || pos + dataLen > limit) return C.TIME_UNSET
                        pos += dataLen
                        checks++
                    } else {
                        return C.TIME_UNSET
                    }
                }
                return C.TIME_UNSET
            }

            private fun getVintLength(firstByte: Int): Int {
                if (firstByte == 0) return -1
                var mask = 0x80
                var len = 1
                while (len <= 8 && (firstByte and mask) == 0) {
                    mask = mask shr 1
                    len++
                }
                return if (len <= 8) len else -1
            }

            private fun readVintValue(buf: ByteArray, offset: Int, length: Int): Long {
                val mask = (0xFF shr length)
                var value = (buf[offset].toInt() and mask).toLong()
                for (i in 1 until length) {
                    value = (value shl 8) or (buf[offset + i].toLong() and 0xFFL)
                }
                return value
            }
        }

        private fun buildHeaders(channel: Channel): Map<String, String> {
            val headers = channel.getHeadersMap().toMutableMap()

            if (!channel.cookie.isNullOrBlank()) {
                headers["Cookie"] = channel.cookie!!
            }

            val referer = headers["Referer"]
            if (!referer.isNullOrBlank() && !headers.containsKey("Origin")) {
                runCatching {
                    val uri = URI(referer)
                    if (uri.scheme != null && uri.host != null) {
                        headers["Origin"] = "${uri.scheme}://${uri.host}"
                    }
                }
            }

            if (headers["User-Agent"].isNullOrBlank()) {
                headers["User-Agent"] = DEFAULT_USER_AGENT
            }

            return headers
        }

        internal fun inferMimeType(url: String): String? {
            val pathOnly = url.substringBefore('?').substringBefore('#')
            when {
                pathOnly.endsWith(".mpd", ignoreCase = true) -> return MimeTypes.APPLICATION_MPD
                pathOnly.endsWith(".m3u8", ignoreCase = true) -> return MimeTypes.APPLICATION_M3U8
            }
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            if (uri != null) {
                when (Util.inferContentType(uri)) {
                    C.CONTENT_TYPE_DASH -> return MimeTypes.APPLICATION_MPD
                    C.CONTENT_TYPE_HLS -> return MimeTypes.APPLICATION_M3U8
                    C.CONTENT_TYPE_SS -> return MimeTypes.APPLICATION_SS
                }
            }
            val lower = url.lowercase(Locale.ROOT)
            return when {
                lower.contains(".mpd") || lower.contains("=mpd") -> MimeTypes.APPLICATION_MPD
                lower.contains(".m3u8") || lower.contains("=m3u8") -> MimeTypes.APPLICATION_M3U8
                else -> null
            }
        }

        private fun isDirectStreamOrMacPortal(url: String): Boolean {
            val lower = url.lowercase()
            val isDirectContainer = lower.endsWith(".ts") || lower.contains(".ts?") || lower.contains("=ts") ||
                lower.endsWith(".mp4") || lower.contains(".mp4?") ||
                lower.endsWith(".mkv") || lower.contains(".mkv?")
            val isMacPortal = lower.contains("mac=") &&
                (lower.contains("stream=") || lower.contains("extension=") || lower.contains("type="))
            return isDirectContainer || isMacPortal
        }

        private fun buildDrmSessionManager(
            channel: Channel,
            httpDataSourceFactory: OkHttpDataSource.Factory,
            headers: Map<String, String>
        ): DefaultDrmSessionManager? {
            val licenseUrl = channel.drmLicenseUrl?.trim().orEmpty()
            val drmScheme = channel.drmScheme?.trim()?.lowercase().orEmpty()

            return runCatching {
                val isInlineJson = licenseUrl.startsWith("{") && licenseUrl.contains("\"keys\"")
                val localKeys = if (isInlineJson) emptyMap() else extractClearKeyPairs(channel)
                when {
                    isInlineJson -> {
                        val callback = LocalMediaDrmCallback(licenseUrl.toByteArray(Charsets.UTF_8))
                        DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .setMultiSession(true)
                            .build(callback)
                    }

                    localKeys.isNotEmpty() -> {
                        val jwkJson = buildClearKeyJwk(localKeys)
                        val callback = LocalMediaDrmCallback(jwkJson.toByteArray(Charsets.UTF_8))
                        DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .setMultiSession(true)
                            .build(callback)
                    }

                    licenseUrl.startsWith("http://", ignoreCase = true) ||
                        licenseUrl.startsWith("https://", ignoreCase = true) -> {
                        val targetUuid = if (drmScheme == "widevine") C.WIDEVINE_UUID else C.CLEARKEY_UUID
                        val callback = HttpMediaDrmCallback(licenseUrl, httpDataSourceFactory).apply {
                            headers.forEach { (key, value) -> setKeyRequestProperty(key, value) }
                        }
                        DefaultDrmSessionManager.Builder()
                            .setUuidAndExoMediaDrmProvider(targetUuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .setMultiSession(true)
                            .build(callback)
                    }

                    else -> null
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to configure DRM session manager", e)
            }.getOrNull()
        }

        private fun extractClearKeyPairs(channel: Channel): Map<String, String> {
            val keys = mutableMapOf<String, String>()

            fun parseKeyString(raw: String?) {
                if (raw.isNullOrBlank() || raw.startsWith("http", ignoreCase = true) || raw.startsWith("{")) return
                raw.split(",").forEach { entry ->
                    val delimiterIndex = entry.indexOfFirst { it == ':' || it == '=' }
                    if (delimiterIndex != -1) {
                        val kid = entry.substring(0, delimiterIndex).replace("-", "").trim()
                        val key = entry.substring(delimiterIndex + 1).replace("-", "").trim()
                        if (kid.length >= 16 && key.length >= 16) {
                            keys[kid] = key
                        }
                    }
                }
            }

            parseKeyString(channel.drmKey)
            parseKeyString(channel.drmLicenseUrl)

            if (!channel.drmKeyId.isNullOrBlank() && !channel.drmKey.isNullOrBlank()) {
                val kid = channel.drmKeyId.replace("-", "").trim()
                val key = channel.drmKey.replace("-", "").trim()
                if (kid.isNotEmpty() && key.isNotEmpty() && !key.contains(":") && !key.contains("=")) {
                    keys[kid] = key
                }
            }

            return keys
        }

        private fun buildClearKeyJwk(keysMap: Map<String, String>): String {
            val keysJsonArray = keysMap.entries.joinToString(",") { (kid, key) ->
                val kidB64 = hexToBase64Url(kid)
                val keyB64 = hexToBase64Url(key)
                """{"kty":"oct","k":"$keyB64","kid":"$kidB64"}"""
            }
            return """{"keys":[$keysJsonArray],"type":"temporary"}"""
        }

        private fun hexToBase64Url(input: String): String {
            val clean = input.replace("-", "").trim()
            if (clean.length != 32) return clean
            return runCatching {
                val bytes = ByteArray(16) { i ->
                    ((Character.digit(clean[i * 2], 16) shl 4) + Character.digit(clean[i * 2 + 1], 16)).toByte()
                }
                Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
            }.getOrDefault(clean)
        }
    }
}
