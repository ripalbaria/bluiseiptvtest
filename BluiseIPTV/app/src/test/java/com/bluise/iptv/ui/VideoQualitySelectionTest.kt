package com.bluise.iptv.ui

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import com.bluise.iptv.ui.PlaybackController.Companion.VIDEO_MODE_AUTO
import com.bluise.iptv.ui.PlaybackController.Companion.VIDEO_MODE_DATA_SAVER
import com.bluise.iptv.ui.PlaybackController.Companion.VIDEO_MODE_HIGH
import com.bluise.iptv.ui.PlaybackController.Companion.selectBestVideoTrackCandidate
import com.bluise.iptv.ui.PlaybackController.Companion.shouldSyncVideoQuality
import com.bluise.iptv.ui.PlaybackController.VideoTrackCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class VideoQualitySelectionTest {

    private val track720p = VideoTrackCandidate(
        groupIndex = 0,
        trackIndex = 0,
        bitrate = 2_498_000,
        width = 1280,
        height = 720,
        isSupported = true
    )

    private val track1080p = VideoTrackCandidate(
        groupIndex = 0,
        trackIndex = 1,
        bitrate = 3_928_000,
        width = 1920,
        height = 1080,
        isSupported = true
    )

    @Test
    fun selectBestVideoTrackCandidate_dataSaverPicksLowestBitrateSupportedTrack() {
        val picked = selectBestVideoTrackCandidate(listOf(track1080p, track720p), VIDEO_MODE_DATA_SAVER)
        assertEquals(track720p, picked)
    }

    @Test
    fun selectBestVideoTrackCandidate_highModePicksHighestBitrateSupportedTrack() {
        val picked = selectBestVideoTrackCandidate(listOf(track720p, track1080p), VIDEO_MODE_HIGH)
        assertEquals(track1080p, picked)
    }

    @Test
    fun selectBestVideoTrackCandidate_autoModeReturnsNull() {
        assertNull(selectBestVideoTrackCandidate(listOf(track720p, track1080p), VIDEO_MODE_AUTO))
        assertNull(selectBestVideoTrackCandidate(emptyList(), VIDEO_MODE_DATA_SAVER))
    }

    @Test
    fun selectBestVideoTrackCandidate_prefersSupportedTracksOverUnsupportedExtremes() {
        val unsupported480p = VideoTrackCandidate(0, 0, 800_000, 854, 480, isSupported = false)
        val supported720p = track720p.copy(trackIndex = 1)
        val supported1080p = track1080p.copy(trackIndex = 2)
        val unsupported4k = VideoTrackCandidate(0, 3, 12_000_000, 3840, 2160, isSupported = false)
        val candidates = listOf(unsupported480p, supported720p, supported1080p, unsupported4k)

        assertEquals(supported720p, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_DATA_SAVER))
        assertEquals(supported1080p, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_HIGH))
    }

    @Test
    fun selectBestVideoTrackCandidate_fallsBackToUnsupportedWhenNoneSupported() {
        val lowUnsupported = VideoTrackCandidate(0, 0, 1_200_000, 854, 480, isSupported = false)
        val highUnsupported = VideoTrackCandidate(0, 1, 4_500_000, 1920, 1080, isSupported = false)
        val candidates = listOf(lowUnsupported, highUnsupported)

        assertEquals(lowUnsupported, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_DATA_SAVER))
        assertEquals(highUnsupported, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_HIGH))
    }

    @Test
    fun selectBestVideoTrackCandidate_fallsBackToResolutionWhenBitrateUnknown() {
        val sd = VideoTrackCandidate(0, 0, Format.NO_VALUE, 854, 480, isSupported = true)
        val hd = VideoTrackCandidate(0, 1, Format.NO_VALUE, 1280, 720, isSupported = true)
        val fhd = VideoTrackCandidate(0, 2, Format.NO_VALUE, 1920, 1080, isSupported = true)
        val candidates = listOf(fhd, sd, hd)

        assertEquals(sd, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_DATA_SAVER))
        assertEquals(fhd, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_HIGH))
    }

    @Test
    fun selectBestVideoTrackCandidate_usesResolutionTieBreakerWhenBitrateEqual() {
        val hdEqualBitrate = VideoTrackCandidate(0, 0, 2_500_000, 1280, 720, isSupported = true)
        val fhdEqualBitrate = VideoTrackCandidate(0, 1, 2_500_000, 1920, 1080, isSupported = true)
        val candidates = listOf(hdEqualBitrate, fhdEqualBitrate)

        assertEquals(hdEqualBitrate, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_DATA_SAVER))
        assertEquals(fhdEqualBitrate, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_HIGH))
    }

    @Test
    fun selectBestVideoTrackCandidate_handlesMultipleVideoGroups() {
        val group0Low = VideoTrackCandidate(0, 0, 900_000, 854, 480, isSupported = true)
        val group1High = VideoTrackCandidate(1, 0, 6_000_000, 1920, 1080, isSupported = true)
        val candidates = listOf(group1High, group0Low)

        assertEquals(group0Low, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_DATA_SAVER))
        assertEquals(group1High, selectBestVideoTrackCandidate(candidates, VIDEO_MODE_HIGH))
    }

    @Test
    fun shouldSyncVideoQuality_detectsSettingsModeChanges() {
        assertTrue(shouldSyncVideoQuality(-1, VIDEO_MODE_DATA_SAVER))
        assertTrue(shouldSyncVideoQuality(VIDEO_MODE_HIGH, VIDEO_MODE_DATA_SAVER))
        assertTrue(shouldSyncVideoQuality(VIDEO_MODE_DATA_SAVER, VIDEO_MODE_AUTO))
        assertFalse(shouldSyncVideoQuality(VIDEO_MODE_DATA_SAVER, VIDEO_MODE_DATA_SAVER))
        assertFalse(shouldSyncVideoQuality(VIDEO_MODE_HIGH, VIDEO_MODE_HIGH))
    }

    @Test
    fun shouldHighlightAutoVideoOption_falseWheneverForcedModeOrOverrideActive() {
        assertTrue(
            TrackSyncDialog.shouldHighlightAutoVideoOption(
                hasVideoOverride = false,
                forceLowestBitrate = false,
                forceHighestBitrate = false
            )
        )
        assertFalse(
            TrackSyncDialog.shouldHighlightAutoVideoOption(
                hasVideoOverride = false,
                forceLowestBitrate = true,
                forceHighestBitrate = false
            )
        )
        assertFalse(
            TrackSyncDialog.shouldHighlightAutoVideoOption(
                hasVideoOverride = false,
                forceLowestBitrate = false,
                forceHighestBitrate = true
            )
        )
        assertFalse(
            TrackSyncDialog.shouldHighlightAutoVideoOption(
                hasVideoOverride = true,
                forceLowestBitrate = false,
                forceHighestBitrate = false
            )
        )
        assertFalse(
            TrackSyncDialog.shouldHighlightAutoVideoOption(
                hasVideoOverride = true,
                forceLowestBitrate = true,
                forceHighestBitrate = true
            )
        )
    }
}
