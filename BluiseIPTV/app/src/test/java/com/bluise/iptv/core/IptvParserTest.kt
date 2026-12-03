package com.bluise.iptv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayInputStream

class IptvParserTest {

    @Test
    fun parseM3u_extractsTvgIdGroupHeadersAndClearKey() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="b4umusic.in" tvg-logo="https://img.test/b4u.png" group-title="Music",B4U Music
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=1234567890abcdef1234567890abcdef:fedcba0987654321fedcba0987654321
            https://cdn.example.com/live/b4u.mpd|User-Agent=CustomAgent&Referer=https://ref.example.com/
        """.trimIndent()

        val channels = IptvParser().parse(ByteArrayInputStream(m3u.toByteArray(Charsets.UTF_8)))
        assertEquals(1, channels.size)

        val ch = channels[0]
        assertEquals("B4U Music", ch.name)
        assertEquals("b4umusic.in", ch.tvgId)
        assertEquals("Music", ch.group)
        assertEquals("https://img.test/b4u.png", ch.logoUrl)
        assertEquals("https://cdn.example.com/live/b4u.mpd", ch.url)
        assertEquals("clearkey", ch.drmScheme)
        assertEquals("1234567890abcdef1234567890abcdef", ch.drmKeyId)
        assertEquals("fedcba0987654321fedcba0987654321", ch.drmKey)
        assertEquals("CustomAgent", ch.userAgent)
        assertEquals("https://ref.example.com/", ch.referer)
        assertNotNull(ch.getHeadersMap()["User-Agent"])
    }
}
