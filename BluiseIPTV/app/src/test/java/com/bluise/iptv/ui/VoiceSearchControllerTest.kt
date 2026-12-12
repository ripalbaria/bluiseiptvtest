package com.bluise.iptv.ui

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchControllerTest {

    @Test
    fun normalizeSearchText_expandsAmpersandPlusAndCleansPunctuation() {
        assertEquals("and pictures hd", VoiceSearchController.normalizeSearchText("&Pictures HD"))
        assertEquals("and tv", VoiceSearchController.normalizeSearchText("&TV"))
        assertEquals("star plus", VoiceSearchController.normalizeSearchText("Star+"))
        assertEquals(
            "naadi dosh 2022 1080p",
            VoiceSearchController.normalizeSearchText("Naadi Dosh (2022) [1080p]")
        )
        assertEquals("", VoiceSearchController.normalizeSearchText("   "))
    }

    @Test
    fun matchesChannelQuery_supportsRawAndVoiceNormalizedQueries() {
        assertTrue(VoiceSearchController.matchesChannelQuery("&Pictures HD", "and pictures"))
        assertTrue(VoiceSearchController.matchesChannelQuery("&Pictures HD", "&Pictures"))
        assertTrue(VoiceSearchController.matchesChannelQuery("&xplor HD", "and xplor"))
        assertTrue(VoiceSearchController.matchesChannelQuery("Star+ Gold", "star plus"))
        assertTrue(VoiceSearchController.matchesChannelQuery("Sony MAX HD", "sony max"))
        assertTrue(VoiceSearchController.matchesChannelQuery("Sony MAX HD", ""))
        assertFalse(VoiceSearchController.matchesChannelQuery("Sony MAX HD", "zee cinema"))
    }

    @Test
    fun selectBestVoiceMatchQuery_prefersCandidateMatchingAvailableChannels() {
        val channels = listOf("Sony MAX HD", "&Pictures HD", "Aastha", "Naadi Dosh (2022)")

        val picked = VoiceSearchController.selectBestVoiceMatchQuery(
            candidates = listOf("end pictures", "and pictures", "and picture"),
            channelNames = channels
        )
        assertEquals("and pictures", picked)

        val fallbackFirst = VoiceSearchController.selectBestVoiceMatchQuery(
            candidates = listOf("  ", "disney channel", "disney world"),
            channelNames = channels
        )
        assertEquals("disney channel", fallbackFirst)

        assertNull(VoiceSearchController.selectBestVoiceMatchQuery(listOf(" ", ""), channels))
    }

    @Test
    fun describeSpeechError_formatsClearDiagnostics() {
        assertTrue(VoiceSearchController.describeSpeechError(SpeechRecognizer.ERROR_AUDIO).contains("ERROR_AUDIO"))
        assertTrue(VoiceSearchController.describeSpeechError(SpeechRecognizer.ERROR_NO_MATCH).contains("ERROR_NO_MATCH"))
        assertTrue(
            VoiceSearchController.describeSpeechError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                .contains("ERROR_SPEECH_TIMEOUT")
        )
        assertTrue(
            VoiceSearchController.describeSpeechError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
                .contains("permission", ignoreCase = true)
        )
        assertTrue(VoiceSearchController.describeSpeechError(999).contains("999"))
    }
}
