package com.bluise.iptv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class EpgManagerTest {

    @Test
    fun parseTime_parsesOffsetsAndDefaultIst() {
        val istExplicit = EpgManager.parseTime("20261203103000 +0530")
        val istDefault = EpgManager.parseTime("20261203103000")
        val utc = EpgManager.parseTime("20261203050000 +0000")

        assertEquals(utc, istExplicit)
        assertEquals(istExplicit, istDefault)
    }

    @Test
    fun parseXmltvStream_sortsUnsortedProgramsAndReturnsHorizontalUpcoming() {
        val nowMs = EpgManager.parseTime("20261203103000 +0530")
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="ch1.in">
                <display-name>B4U Music</display-name>
              </channel>
              <programme start="20261203120000 +0530" stop="20261203130000 +0530" channel="ch1.in">
                <title>Afternoon Beats</title>
              </programme>
              <programme start="20261125070000 +0530" stop="20261125080000 +0530" channel="ch1.in">
                <title>Too Old Pruned Show</title>
              </programme>
              <programme start="20261203070000 +0530" stop="20261203080000 +0530" channel="ch1.in">
                <title>Earlier Catchup Show</title>
              </programme>
              <programme start="20261203100000 +0530" stop="20261203110000 +0530" channel="ch1.in">
                <title>Morning Masala</title>
              </programme>
              <programme start="20261203110000 +0530" stop="20261203120000 +0530" channel="ch1.in">
                <title>Midday Hits</title>
              </programme>
            </tv>
        """.trimIndent()

        val epg = HashMap<String, ArrayList<EpgProgram>>()
        val index = HashMap<String, String>()
        val kept = EpgManager.parseXmltvStream(
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            nowMs = nowMs,
            targetEpg = epg,
            targetIndex = index,
            customParser = KXmlParser()
        )

        assertEquals(4, kept) // 8-day-old show pruned; 3.5h-old catchup show kept within 7-day window
        EpgManager.setDataForTesting(epg, index)

        val current = EpgManager.getCurrentProgram("ch1.in", "B4U Music", nowMs)
        assertNotNull(current)
        assertEquals("Morning Masala", current!!.title)

        val upcoming = EpgManager.getCurrentAndUpcomingPrograms("ch1.in", "B4U Music", maxCount = 5, nowMs = nowMs)
        assertEquals(listOf("Morning Masala", "Midday Hits", "Afternoon Beats"), upcoming.map { it.title })

        val catchupTimeline = EpgManager.getTimelineWithCatchup(
            tvgId = "ch1.in",
            channelName = "B4U Music",
            catchupDays = 7,
            maxUpcoming = 5,
            nowMs = nowMs
        )
        assertEquals(
            listOf("Earlier Catchup Show", "Morning Masala", "Midday Hits", "Afternoon Beats"),
            catchupTimeline.programs.map { it.title }
        )
        assertEquals(1, catchupTimeline.liveIndex)
        assertEquals(1, catchupTimeline.pastCount)

        val noCatchupTimeline = EpgManager.getTimelineWithCatchup(
            tvgId = "ch1.in",
            channelName = "B4U Music",
            catchupDays = 0,
            maxUpcoming = 5,
            nowMs = nowMs
        )
        assertEquals(listOf("Morning Masala", "Midday Hits", "Afternoon Beats"), noCatchupTimeline.programs.map { it.title })
        assertEquals(0, noCatchupTimeline.liveIndex)
        assertEquals(0, noCatchupTimeline.pastCount)

        // Boundary check: exactly at 11:00:00, Midday Hits should be active, not Morning Masala
        val boundaryMs = EpgManager.parseTime("20261203110000 +0530")
        val atBoundary = EpgManager.getCurrentProgram(null, "B4U Music", boundaryMs)
        assertEquals("Midday Hits", atBoundary?.title)
    }

    @Test
    fun resolveChannel_prefersSdOverHdWhenChannelIsNotHd() {
        val nowMs = 1_000_000L
        val epg = mapOf(
            "sony.hd" to listOf(EpgProgram("HD Show", 900_000L, 1_100_000L)),
            "sony.sd" to listOf(EpgProgram("SD Show", 900_000L, 1_100_000L))
        )
        val index = linkedMapOf(
            "sonysabhd" to "sony.hd",
            "sonysab" to "sony.sd"
        )
        EpgManager.setDataForTesting(epg, index)

        assertEquals("SD Show", EpgManager.getCurrentProgram(null, "Sony SAB", nowMs)?.title)
        assertEquals("HD Show", EpgManager.getCurrentProgram(null, "Sony SAB HD", nowMs)?.title)
        assertNull(EpgManager.getCurrentProgram(null, "Unknown Channel XYZ", nowMs))
    }

    @Test
    fun concurrentReadsAndSwaps_areThreadSafe() {
        val baseStart = 10_000L
        val epg = mapOf(
            "ch1" to listOf(
                EpgProgram("Show 1", baseStart, baseStart + 5_000L),
                EpgProgram("Show 2", baseStart + 5_000L, baseStart + 10_000L)
            )
        )
        val index = mapOf("testch" to "ch1")
        EpgManager.setDataForTesting(epg, index)

        val pool = Executors.newFixedThreadPool(4)
        val latch = CountDownLatch(4)
        var failed = false

        repeat(4) { workerIdx ->
            pool.execute {
                try {
                    repeat(200) { iter ->
                        if (workerIdx == 0 && iter % 25 == 0) {
                            EpgManager.setDataForTesting(epg, index)
                        } else {
                            val list = EpgManager.getCurrentAndUpcomingPrograms("ch1", "Test Ch", 5, baseStart + 1_000L)
                            assertTrue(list.isNotEmpty())
                        }
                    }
                } catch (_: Throwable) {
                    failed = true
                } finally {
                    latch.countDown()
                }
            }
        }

        assertTrue(latch.await(10, TimeUnit.SECONDS))
        pool.shutdown()
        assertTrue(!failed)
    }

    @Test
    fun resolveChannel_isStrictAndRejectsMovieTitlesAndPartialSubstrings() {
        val nowMs = EpgManager.parseTime("20261203181500 +0530")
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <channel id="641">
                <display-name>Asmita News</display-name>
              </channel>
              <channel id="815">
                <display-name>Ben 10</display-name>
              </channel>
              <channel id="164">
                <display-name>TravelXP HD</display-name>
              </channel>
              <channel id="Sony.HD">
                <display-name>Sony SAB HD</display-name>
              </channel>
              <programme start="20261203180000 +0530" stop="20261203190000 +0530" channel="641">
                <title>Asmita News</title>
              </programme>
              <programme start="20261203180000 +0530" stop="20261203190000 +0530" channel="815">
                <title>Ben 10</title>
              </programme>
              <programme start="20261203180000 +0530" stop="20261203190000 +0530" channel="164">
                <title>Best From the Rest</title>
              </programme>
              <programme start="20261203180000 +0530" stop="20261203190000 +0530" channel="Sony.HD">
                <title>Taarak Mehta</title>
              </programme>
            </tv>
        """.trimIndent()

        val epg = HashMap<String, ArrayList<EpgProgram>>()
        val index = HashMap<String, String>()
        EpgManager.parseXmltvStream(
            ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)),
            nowMs = nowMs,
            targetEpg = epg,
            targetIndex = index,
            customParser = KXmlParser()
        )
        EpgManager.setDataForTesting(epg, index)

        // Exact & normalized tvg-id matches succeed even if channel display name differs
        assertEquals("Best From the Rest", EpgManager.getCurrentProgram("164", "Travelxp HD", nowMs)?.title)
        assertEquals("Best From the Rest", EpgManager.getCurrentProgram(" 164 ", "Mismatched Name", nowMs)?.title)
        assertEquals("Taarak Mehta", EpgManager.getCurrentProgram("sonyhd", "Other", nowMs)?.title)

        // Strict cleaned display-name match works without tvg-id
        assertEquals("Best From the Rest", EpgManager.getCurrentProgram(null, "Travelxp HD", nowMs)?.title)
        assertEquals("Asmita News", EpgManager.getCurrentProgram("", "asmita news", nowMs)?.title)

        // Movie titles and partial substrings must never fuzzy-match channels or channel IDs
        val nonMatchingTitles = listOf(
            "Dalimb (2026) DS4K WEB-DL [Hindi]",
            "1917 (2019) BluRay [Hindi (Studio)]",
            "Oh My Ghost (2022) UNCUT DS4K",
            "My Crazy Feminist Girlfriend (2026)",
            "7 Dogs (2026) WEB-DL [Hindi (Line)]",
            "Asmita",
            "Travelxp",
            "Sony",
            "641",
            "164"
        )
        for (movieOrPartial in nonMatchingTitles) {
            assertNull("Expected no match for '$movieOrPartial'", EpgManager.getCurrentProgram(null, movieOrPartial, nowMs))
            val timeline = EpgManager.getTimelineWithCatchup(
                tvgId = null,
                channelName = movieOrPartial,
                catchupDays = 7,
                maxUpcoming = 3,
                nowMs = nowMs
            )
            assertTrue("Expected empty timeline for '$movieOrPartial'", timeline.programs.isEmpty())
            assertEquals(0, timeline.pastCount)
        }
    }
}
