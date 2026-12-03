package com.bluise.iptv.core

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class CatchupParserAndUrlTest {

    @Test
    fun parseM3U_extractsCatchupMetadataPipeOverrideAndDrm() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="164" tvg-name="Travelxp HD" tvg-logo="https://jiotv.catchup.cdn.jio.com/dare_images/images/Travel_XP_HD.png" group-title="Lifestyle" catchup="default" catchup-days="7" catchup-source="https://jiotvcod.cdn.jio.com/bpk-tv/Travel_XP_HD_MOB/WDVCatchup/index.mpd?begin={utc:YmdTHMS}&end={utcend:YmdTHMS}|Cookie=__hdnea__=st=catchup123~exp=catchup999~acl=/*~hmac=deadbeef&User-Agent=PlayTV/7.1.5 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7", Travelxp HD
            #KODIPROP:inputstream.adaptive.manifest_type=mpd
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=157cd1bd71a256fe8ab763ba280320e5:6befde8b90b6926423cc83775b8dcb59
            #EXTVLCOPT:http-user-agent=LiveAgent/1.0
            #EXTHTTP:{"cookie":"__hdnea__=st=live000~exp=live111~acl=/*~hmac=cafe"}
            https://jiotvmblive.cdn.jio.com/bpk-tv/Travel_XP_HD_MOB/WDVLive/index.mpd
        """.trimIndent()

        val channels = IptvParser().parseM3U(ByteArrayInputStream(m3u.toByteArray(Charsets.UTF_8)))
        assertEquals(1, channels.size)

        val ch = channels[0]
        assertEquals("Travelxp HD", ch.name)
        assertEquals("164", ch.tvgId)
        assertEquals("default", ch.catchupType)
        assertEquals(7, ch.catchupDays)
        assertTrue(ch.hasCatchupSupport())
        assertEquals(MimeTypes.APPLICATION_MPD, ch.mimeTypeHint)
        assertEquals("LiveAgent/1.0", ch.userAgent)
        assertEquals("__hdnea__=st=live000~exp=live111~acl=/*~hmac=cafe", ch.cookie)
        assertEquals("clearkey", ch.drmScheme)
        assertEquals("157cd1bd71a256fe8ab763ba280320e5", ch.drmKeyId)
        assertEquals("6befde8b90b6926423cc83775b8dcb59", ch.drmKey)

        // 18:00 - 18:30 IST = 12:30 - 13:00 UTC
        val progStartMs = EpgManager.parseTime("20261203180000 +0530")
        val progEndMs = EpgManager.parseTime("20261203183000 +0530")
        val prog = EpgProgram("Travel Show", progStartMs, progEndMs)

        val req = CatchupUrlBuilder.buildCatchupRequest(ch, prog)
        assertNotNull(req)
        val catchupCh = req!!.playbackChannel
        assertEquals(
            "https://jiotvcod.cdn.jio.com/bpk-tv/Travel_XP_HD_MOB/WDVCatchup/index.mpd?begin=20261203T123000&end=20261203T130000",
            catchupCh.url
        )
        assertEquals("__hdnea__=st=catchup123~exp=catchup999~acl=/*~hmac=deadbeef", catchupCh.cookie)
        assertEquals("PlayTV/7.1.5 (Linux;Android 8.1.0) ExoPlayerLib/2.11.7", catchupCh.userAgent)
        assertEquals("clearkey", catchupCh.drmScheme)
        assertEquals("157cd1bd71a256fe8ab763ba280320e5", catchupCh.drmKeyId)
        assertEquals("6befde8b90b6926423cc83775b8dcb59", catchupCh.drmKey)
    }

    @Test
    fun buildCatchupRequest_startOverClampsEndBeforeNowAndSupportsAppendMode() {
        val ch = Channel(
            name = "News Live",
            url = "https://cdn.test/live/index.mpd",
            catchupType = "append",
            catchupDays = 3,
            catchupSource = "?begin={utc}&end={utcend}"
        )
        val startMs = 1_700_000_000_000L
        val endMs = startMs + 1_800_000L // +30 min
        val nowMs = startMs + 600_000L  // currently 10 min into show
        val prog = EpgProgram("Evening News", startMs, endMs)

        val startOverReq = CatchupUrlBuilder.buildCatchupRequest(
            baseChannel = ch,
            program = prog,
            isStartOver = true,
            nowMs = nowMs
        )
        assertNotNull(startOverReq)
        val expectedEndSec = (nowMs - 30_000L) / 1000L
        assertEquals(
            "https://cdn.test/live/index.mpd?begin=${startMs / 1000L}&end=$expectedEndSec",
            startOverReq!!.playbackChannel.url
        )

        val dollarAndUnknown = CatchupUrlBuilder.expandTemplate(
            "https://cdn.test/\${start}/\${end}/{unknown}/{unclosed",
            startMs = startMs,
            endMs = endMs,
            nowMs = nowMs
        )
        assertEquals(
            "https://cdn.test/${startMs / 1000L}/${endMs / 1000L}/{unknown}/{unclosed",
            dollarAndUnknown
        )
    }
}
