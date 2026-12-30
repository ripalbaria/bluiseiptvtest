package com.bluise.iptv.core

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import java.net.InetAddress
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerEngineConfigTest {

    @Test
    fun inferIsLiveStream_distinguishesVodFromLive() {
        assertFalse(PlayerEngine.inferIsLiveStream("https://cdn.example.com/movies/film.mp4?token=123", null, null))
        assertFalse(PlayerEngine.inferIsLiveStream("https://cdn.example.com/series/ep1.mkv", null, null))

        val vodHls = """
            #EXTM3U
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg0.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertFalse(PlayerEngine.inferIsLiveStream("https://cdn.example.com/vod/index.m3u8", MimeTypes.APPLICATION_M3U8, vodHls))

        val liveHls = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:100
            #EXTINF:6.0,
            seg100.ts
        """.trimIndent()
        assertTrue(PlayerEngine.inferIsLiveStream("https://cdn.example.com/live/index.m3u8", MimeTypes.APPLICATION_M3U8, liveHls))
        assertTrue(PlayerEngine.inferIsLiveStream("https://cdn.example.com/live/stream.ts", null, null))

        val staticDash = """<MPD type="static" mediaPresentationDuration="PT1H"></MPD>"""
        assertFalse(PlayerEngine.inferIsLiveStream("https://cdn.example.com/vod.mpd", MimeTypes.APPLICATION_MPD, staticDash))
    }

    @Test
    fun buildMediaItemBuilder_onlySetsLiveConfigForLiveStreams() {
        val vodItem = PlayerEngine.buildMediaItemBuilder("https://cdn.example.com/movie.mkv", null, isLiveStream = false).build()
        assertEquals(MediaItem.LiveConfiguration.UNSET, vodItem.liveConfiguration)

        val liveItem = PlayerEngine.buildMediaItemBuilder("https://cdn.example.com/live.m3u8", null, isLiveStream = true).build()
        assertEquals(40_000L, liveItem.liveConfiguration.targetOffsetMs)
        assertEquals(50_000L, liveItem.liveConfiguration.maxOffsetMs)
        assertEquals(1f, liveItem.liveConfiguration.minPlaybackSpeed)
        assertEquals(1f, liveItem.liveConfiguration.maxPlaybackSpeed)
    }

    @Test
    fun dohResolverAndLocalHostDetection_workAsExpected() {
        assertNull(PlayerEngine.buildDohResolver(PlayerEngine.DOH_OFF))
        assertNotNull(PlayerEngine.buildDohResolver(PlayerEngine.DOH_CLOUDFLARE))
        assertNotNull(PlayerEngine.buildDohResolver(PlayerEngine.DOH_GOOGLE))
        assertNotNull(PlayerEngine.buildDohResolver(PlayerEngine.DOH_ADGUARD))

        assertTrue(PlayerEngine.isLocalOrIpHost("192.168.1.50"))
        assertTrue(PlayerEngine.isLocalOrIpHost("localhost"))
        assertTrue(PlayerEngine.isLocalOrIpHost("tvbox.local"))
        assertTrue(PlayerEngine.isLocalOrIpHost("::1"))
        assertFalse(PlayerEngine.isLocalOrIpHost("stream.example.com"))
    }

    @Test
    fun audioSyncOffset_clampsWithinRange() {
        PlayerEngine.setAudioSyncOffsetMs(150L)
        assertEquals(150L, PlayerEngine.getAudioSyncOffsetMs())

        PlayerEngine.setAudioSyncOffsetMs(5000L)
        assertEquals(2000L, PlayerEngine.getAudioSyncOffsetMs())

        PlayerEngine.setAudioSyncOffsetMs(-5000L)
        assertEquals(-2000L, PlayerEngine.getAudioSyncOffsetMs())

        PlayerEngine.setAudioSyncOffsetMs(0L)
        assertEquals(0L, PlayerEngine.getAudioSyncOffsetMs())
    }

    @Test
    fun buildAudioSyncKey_matchesBothTvgIdAndChannelName() {
        val ch1 = Channel(name = "Star Gold", url = "https://cdn.test/1.m3u8?token=aaa", tvgId = "stargold.in")
        val ch1NewToken = Channel(name = "  star gold ", url = "https://cdn.test/1.m3u8?token=bbb", tvgId = "StarGold.in")
        val chSameNameDifferentTvgId = Channel(name = "Star Gold", url = "https://cdn.test/2.m3u8", tvgId = "stargold.us")
        val chDifferentNameSameTvgId = Channel(name = "Star Gold HD", url = "https://cdn.test/3.m3u8", tvgId = "stargold.in")

        assertEquals(PlayerEngine.buildAudioSyncKey(ch1), PlayerEngine.buildAudioSyncKey(ch1NewToken))
        assertNotEquals(PlayerEngine.buildAudioSyncKey(ch1), PlayerEngine.buildAudioSyncKey(chSameNameDifferentTvgId))
        assertNotEquals(PlayerEngine.buildAudioSyncKey(ch1), PlayerEngine.buildAudioSyncKey(chDifferentNameSameTvgId))
    }

    @Test
    fun probeMimeCache_storesAndResolvesMimeAndDirectSentinel() {
        PlayerEngine.clearProbeCache()
        val hlsUrl = "https://stream.example.com/play?id=1"
        val tsUrl = "https://stream.example.com/play?id=2"

        PlayerEngine.putCachedProbeMime(hlsUrl, MimeTypes.APPLICATION_M3U8)
        PlayerEngine.putCachedProbeMime(tsUrl, null)

        val cachedHls = PlayerEngine.getCachedProbeMime(hlsUrl)
        val cachedTs = PlayerEngine.getCachedProbeMime(tsUrl)
        assertNotNull(cachedHls)
        assertNotNull(cachedTs)
        assertEquals(MimeTypes.APPLICATION_M3U8, PlayerEngine.resolveCachedMimeType(cachedHls!!))
        assertNull(PlayerEngine.resolveCachedMimeType(cachedTs!!))

        PlayerEngine.clearProbeCache()
    }

    @Test
    fun sanitizeUrlForLog_stripsUserInfoQueryAndFragment() {
        assertEquals(
            "https://cdn.example.com:8443/live/ch1.m3u8",
            PlayerEngine.sanitizeUrlForLog(
                "https://user:secretpass@cdn.example.com:8443/live/ch1.m3u8?token=xyz123#frag"
            )
        )
        assertEquals(
            "http://192.168.1.10/stream.ts",
            PlayerEngine.sanitizeUrlForLog("http://token123@192.168.1.10/stream.ts?auth=1")
        )
        assertEquals(
            "https://example.com/guide.xml.gz",
            PlayerEngine.sanitizeUrlForLog("https://example.com/guide.xml.gz?key=abc")
        )
        assertEquals(
            "http://badhost.test/live path/ch.ts",
            PlayerEngine.sanitizeUrlForLog("http://user:pw@badhost.test/live path/ch.ts?secret=9#top")
        )
        assertEquals("", PlayerEngine.sanitizeUrlForLog("   "))
    }

    @Test
    fun inferIsLiveFromHttpHeaders_detectsExtensionlessVodMkvAndKeepsLiveTs() {
        assertFalse(
            PlayerEngine.inferIsLiveFromHttpHeaders(
                finalUrl = "https://cdn37.pixeldrain.eu.cc/api/file/zzvFXXZa",
                contentType = "video/x-matroska",
                contentDisposition = """inline; filename="Naadi Dosh 2022.mkv"""",
                contentLength = 3_513_184_641L,
                contentRange = null,
                acceptRanges = "bytes"
            )
        )

        assertFalse(
            PlayerEngine.inferIsLiveFromHttpHeaders(
                finalUrl = "https://cdn.example.com/download?id=99",
                contentType = "application/octet-stream",
                contentDisposition = """attachment; filename="movie.mp4"""",
                contentLength = 2048L,
                contentRange = "bytes 0-2047/1500000000",
                acceptRanges = "bytes"
            )
        )

        assertTrue(
            PlayerEngine.inferIsLiveFromHttpHeaders(
                finalUrl = "https://iptv.example.com/live/1234",
                contentType = "video/mp2t",
                contentDisposition = null,
                contentLength = -1L,
                contentRange = null,
                acceptRanges = null
            )
        )

        assertTrue(
            PlayerEngine.inferIsLiveFromHttpHeaders(
                finalUrl = "https://iptv.example.com/live/chunked",
                contentType = "application/octet-stream",
                contentDisposition = null,
                contentLength = 2048L,
                contentRange = "bytes 0-2047/*",
                acceptRanges = "bytes"
            )
        )
    }

    @Test
    fun probeResultCache_preservesResolvedFinalUrlAndRespectsTtl() {
        PlayerEngine.clearProbeCache()
        val redirector = "https://cine-one-psi.vercel.app/play?url=abc"
        val resolved = "https://cdn37.pixeldrain.eu.cc/api/file/zzvFXXZa"

        PlayerEngine.putCachedProbeResult(
            originalUrl = redirector,
            finalUrl = resolved,
            mimeType = null,
            isLive = false,
            nowMs = 1_000_000L
        )

        val hit = PlayerEngine.getCachedProbeResult(redirector, nowMs = 1_060_000L)
        assertNotNull(hit)
        assertEquals(resolved, hit!!.finalUrl)
        assertNull(hit.mimeType)
        assertFalse(hit.isLive)

        val expired = PlayerEngine.getCachedProbeResult(redirector, nowMs = 1_300_000L)
        assertNull(expired)

        PlayerEngine.clearProbeCache()
    }

    @Test
    fun dohCache_hitsWithin5MinTtlExpiresAndClearsOnModeChange() {
        PlayerEngine.clearDohCache()
        PlayerEngine.configureDoh(PlayerEngine.DOH_CLOUDFLARE)

        val host = "jiotvbpkstb.cdn.jio.com"
        val ip = listOf(InetAddress.getByAddress(host, byteArrayOf(1, 2, 3, 4)))

        PlayerEngine.putCachedDohResult(
            mode = PlayerEngine.DOH_CLOUDFLARE,
            hostname = host,
            addresses = ip,
            nowMs = 1_000_000L
        )

        val hit = PlayerEngine.getCachedDohResult(
            mode = PlayerEngine.DOH_CLOUDFLARE,
            hostname = " Jiotvbpkstb.Cdn.Jio.Com ",
            nowMs = 1_250_000L
        )
        assertNotNull(hit)
        assertEquals(ip, hit)

        // Different DoH mode must not reuse Cloudflare entry
        assertNull(
            PlayerEngine.getCachedDohResult(
                mode = PlayerEngine.DOH_GOOGLE,
                hostname = host,
                nowMs = 1_060_000L
            )
        )

        // Same-mode re-configure keeps cache intact; switching mode clears cache
        PlayerEngine.configureDoh(PlayerEngine.DOH_CLOUDFLARE)
        assertNotNull(
            PlayerEngine.getCachedDohResult(
                mode = PlayerEngine.DOH_CLOUDFLARE,
                hostname = host,
                nowMs = 1_060_000L
            )
        )

        // Expired after 5 minutes (300_000 ms)
        assertNull(
            PlayerEngine.getCachedDohResult(
                mode = PlayerEngine.DOH_CLOUDFLARE,
                hostname = host,
                nowMs = 1_300_001L
            )
        )

        // Switching DoH mode clears cached entries immediately
        PlayerEngine.putCachedDohResult(
            mode = PlayerEngine.DOH_CLOUDFLARE,
            hostname = host,
            addresses = ip,
            nowMs = 2_000_000L
        )
        PlayerEngine.configureDoh(PlayerEngine.DOH_GOOGLE)
        assertNull(
            PlayerEngine.getCachedDohResult(
                mode = PlayerEngine.DOH_CLOUDFLARE,
                hostname = host,
                nowMs = 2_010_000L
            )
        )

        PlayerEngine.clearDohCache()
        PlayerEngine.configureDoh(PlayerEngine.DOH_OFF)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun prioritizeHardwareDecoders_placesHardwareBeforeSoftwareAndPreservesOrder() {
        val swGoogle = MediaCodecInfo.newInstance(
            "c2.android.avc.decoder",
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H264,
            null,
            false,
            true,
            false,
            false,
            false
        )
        val vendorHybrid = MediaCodecInfo.newInstance(
            "OMX.vendor.avc.decoder",
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H264,
            null,
            false,
            false,
            true,
            false,
            false
        )
        val hwPrimary = MediaCodecInfo.newInstance(
            "c2.qti.avc.decoder",
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H264,
            null,
            true,
            false,
            true,
            false,
            false
        )
        val hwSecondary = MediaCodecInfo.newInstance(
            "OMX.qcom.video.decoder.avc",
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H264,
            null,
            true,
            false,
            true,
            false,
            false
        )

        val prioritized = PlayerEngine.prioritizeHardwareDecoders(
            listOf(swGoogle, vendorHybrid, hwPrimary, hwSecondary)
        )

        assertEquals(
            listOf(
                "c2.qti.avc.decoder",
                "OMX.qcom.video.decoder.avc",
                "OMX.vendor.avc.decoder",
                "c2.android.avc.decoder"
            ),
            prioritized.map { it.name }
        )

        val singleSw = listOf(swGoogle)
        assertEquals(singleSw, PlayerEngine.prioritizeHardwareDecoders(singleSw))
    }

    @Test
    fun utcTimingRequest_matchesOnlyAkamaiIsoEndpoint() {
        assertTrue(PlayerEngine.isUtcTimingRequest("https://time.akamai.com/?iso".toHttpUrl()))
        assertTrue(PlayerEngine.isUtcTimingRequest("http://time.akamai.com/?iso=1".toHttpUrl()))
        assertFalse(PlayerEngine.isUtcTimingRequest("https://time.akamai.com/".toHttpUrl()))
        assertFalse(PlayerEngine.isUtcTimingRequest("https://example.com/?iso".toHttpUrl()))
        assertFalse(
            PlayerEngine.isUtcTimingRequest(
                "https://jiotvbpkstb.cdn.jio.com/bpk-tv/Star_Plus_HD_BTS/WDVLive/index.mpd".toHttpUrl()
            )
        )
    }

    @Test
    fun utcClockCache_parsesAdvancesExpiresAndRejectsInvalid() {
        PlayerEngine.clearUtcClockCache()
        assertNull(PlayerEngine.getCachedUtcIso(elapsedNowMs = 1_000L))
        assertFalse(PlayerEngine.recordUtcIsoSample("not-a-timestamp", elapsedNowMs = 1_000L))
        assertNull(PlayerEngine.getCachedUtcIso(elapsedNowMs = 1_000L))

        assertTrue(PlayerEngine.recordUtcIsoSample("\uFEFF2026-12-19T06:00:00.250Z\n", elapsedNowMs = 10_000L))
        assertEquals("2026-12-19T06:00:00Z", PlayerEngine.getCachedUtcIso(elapsedNowMs = 10_000L))
        assertEquals("2026-12-19T06:02:30Z", PlayerEngine.getCachedUtcIso(elapsedNowMs = 160_000L))
        // Expires after 5 minutes (300_000 ms)
        assertNull(PlayerEngine.getCachedUtcIso(elapsedNowMs = 310_001L))
        // Clock rollback miss
        assertNull(PlayerEngine.getCachedUtcIso(elapsedNowMs = 9_999L))

        // Timezone offset (+05:30) converts to UTC
        val istMs = PlayerEngine.parseIso8601UtcMs("2026-12-19T11:30:00+05:30")
        assertNotNull(istMs)
        assertEquals("2026-12-19T06:00:00Z", PlayerEngine.formatIso8601Utc(istMs!!))

        PlayerEngine.clearUtcClockCache()
    }

    @Test
    fun inferMimeType_fastPathMatchesDashAndHlsExtensions() {
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            PlayerEngine.inferMimeType("https://jiotvbpkstb.cdn.jio.com/bpk-tv/Star_Plus_HD_BTS/WDVLive/index.mpd")
        )
        assertEquals(
            MimeTypes.APPLICATION_MPD,
            PlayerEngine.inferMimeType("https://cdn.example.com/live/ch.MPD?token=abc")
        )
        assertEquals(
            MimeTypes.APPLICATION_M3U8,
            PlayerEngine.inferMimeType("https://cdn.example.com/live/index.m3u8?exp=123")
        )
        assertNull(PlayerEngine.inferMimeType("https://cdn.example.com/movie.mp4"))
    }

    @Test
    fun shouldForceHttp1ForPlayback_onlyTargetsProgressiveVod() {
        assertTrue(PlayerEngine.shouldForceHttp1ForPlayback(isLiveStream = false, forcedMimeType = null))
        assertFalse(PlayerEngine.shouldForceHttp1ForPlayback(isLiveStream = true, forcedMimeType = null))
        assertFalse(
            PlayerEngine.shouldForceHttp1ForPlayback(
                isLiveStream = true,
                forcedMimeType = MimeTypes.APPLICATION_MPD
            )
        )
        assertFalse(
            PlayerEngine.shouldForceHttp1ForPlayback(
                isLiveStream = false,
                forcedMimeType = MimeTypes.APPLICATION_M3U8
            )
        )
    }
}
