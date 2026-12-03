package com.bluise.iptv.core

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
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
        assertEquals(30_000L, liveItem.liveConfiguration.targetOffsetMs)
        assertEquals(0.96f, liveItem.liveConfiguration.minPlaybackSpeed)
        assertEquals(1.04f, liveItem.liveConfiguration.maxPlaybackSpeed)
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
}
