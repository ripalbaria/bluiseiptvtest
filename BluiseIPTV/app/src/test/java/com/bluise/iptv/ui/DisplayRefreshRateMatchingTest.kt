package com.bluise.iptv.ui

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import com.bluise.iptv.ui.PlaybackController.Companion.formatRateForHud
import com.bluise.iptv.ui.PlaybackController.Companion.selectBestDisplayModeId
import com.bluise.iptv.ui.PlaybackController.Companion.snapStandardFrameRate
import com.bluise.iptv.ui.PlaybackController.DisplayModeCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(UnstableApi::class)
class DisplayRefreshRateMatchingTest {

    private val mode4k60 = DisplayModeCandidate(1, 3840, 2160, 60.0f)
    private val mode4k59_94 = DisplayModeCandidate(2, 3840, 2160, 59.94f)
    private val mode4k50 = DisplayModeCandidate(3, 3840, 2160, 50.0f)
    private val mode4k24 = DisplayModeCandidate(4, 3840, 2160, 24.0f)
    private val mode4k23_976 = DisplayModeCandidate(5, 3840, 2160, 23.976f)

    @Test
    fun selectBestDisplayModeId_prefersExact23_976Over24Hz() {
        val supported = listOf(mode4k60, mode4k59_94, mode4k50, mode4k24, mode4k23_976)
        assertEquals(mode4k23_976.modeId, selectBestDisplayModeId(23.976f, mode4k60, supported))
        assertEquals(mode4k24.modeId, selectBestDisplayModeId(24.0f, mode4k60, supported))
    }

    @Test
    fun selectBestDisplayModeId_fallsBackTo24HzFor23_976WhenExactUnavailable() {
        val supported = listOf(mode4k60, mode4k50, mode4k24)
        assertEquals(mode4k24.modeId, selectBestDisplayModeId(23.976f, mode4k60, supported))
    }

    @Test
    fun selectBestDisplayModeId_matches25fpsAnd50fpsTo50Hz() {
        val supported = listOf(mode4k60, mode4k50, mode4k24)
        assertEquals(mode4k50.modeId, selectBestDisplayModeId(25.0f, mode4k60, supported))
        assertEquals(mode4k50.modeId, selectBestDisplayModeId(50.0f, mode4k60, supported))
    }

    @Test
    fun selectBestDisplayModeId_prefers59_94HzFor29_97fpsAnd59_94fps() {
        val supported = listOf(mode4k60, mode4k59_94, mode4k50)
        assertEquals(mode4k59_94.modeId, selectBestDisplayModeId(29.97f, mode4k60, supported))
        assertEquals(mode4k59_94.modeId, selectBestDisplayModeId(59.94f, mode4k60, supported))
        assertEquals(mode4k60.modeId, selectBestDisplayModeId(60.0f, mode4k60, supported))
    }

    @Test
    fun selectBestDisplayModeId_neverDowngradesPhysicalResolution() {
        val lowerResExact23_976 = DisplayModeCandidate(9, 1920, 1080, 23.976f)
        val supported = listOf(mode4k60, mode4k24, lowerResExact23_976)

        assertEquals(mode4k24.modeId, selectBestDisplayModeId(23.976f, mode4k60, supported))
    }

    @Test
    fun selectBestDisplayModeId_matches24fpsTo120HzMultipleOnHighRefreshPanels() {
        val phone60 = DisplayModeCandidate(1, 1080, 2400, 60.0f)
        val phone120 = DisplayModeCandidate(2, 1080, 2400, 120.0f)

        assertEquals(phone120.modeId, selectBestDisplayModeId(24.0f, phone60, listOf(phone60, phone120)))
    }

    @Test
    fun selectBestDisplayModeId_returnsNullWhenFpsUnknownOrNoCleanMatch() {
        val phone60 = DisplayModeCandidate(1, 1080, 2400, 60.0f)
        val phone120 = DisplayModeCandidate(2, 1080, 2400, 120.0f)

        assertNull(selectBestDisplayModeId(Format.NO_VALUE.toFloat(), mode4k60, listOf(mode4k60, mode4k24)))
        assertNull(selectBestDisplayModeId(0f, mode4k60, listOf(mode4k60, mode4k24)))
        assertNull(selectBestDisplayModeId(25.0f, phone60, listOf(phone60, phone120)))
        assertNull(selectBestDisplayModeId(24.0f, mode4k60, listOf(mode4k60)))
    }

    @Test
    fun snapStandardFrameRate_snapsMeasuredBroadcastRatesAccurately() {
        assertEquals(23.976f, snapStandardFrameRate(23.974f), 0.001f)
        assertEquals(24.0f, snapStandardFrameRate(24.02f), 0.001f)
        assertEquals(25.0f, snapStandardFrameRate(24.98f), 0.001f)
        assertEquals(29.97f, snapStandardFrameRate(29.96f), 0.001f)
        assertEquals(50.0f, snapStandardFrameRate(50.04f), 0.001f)
        assertEquals(59.94f, snapStandardFrameRate(59.92f), 0.001f)
        assertEquals(60.0f, snapStandardFrameRate(60.02f), 0.001f)
        assertEquals(Format.NO_VALUE.toFloat(), snapStandardFrameRate(-1f), 0.001f)
    }

    @Test
    fun formatRateForHud_formatsIntegersAndDecimalsCleanly() {
        assertEquals("25", formatRateForHud(25.0f))
        assertEquals("50", formatRateForHud(50.0f))
        assertEquals("60", formatRateForHud(60.0f))
        assertEquals("23.98", formatRateForHud(23.976f))
        assertEquals("59.94", formatRateForHud(59.94f))
    }
}
