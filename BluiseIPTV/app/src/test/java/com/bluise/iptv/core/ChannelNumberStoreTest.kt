package com.bluise.iptv.core

import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import com.bluise.iptv.ui.RemoteNumberZapper
import com.bluise.iptv.ui.TvFocusLinearLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChannelNumberStoreTest {

    private fun ch(name: String, tvgId: String? = null, url: String = "https://cdn.example/$name.mpd") =
        Channel(name = name, url = url, group = "All", tvgId = tvgId)

    @Test
    fun scopedMultiPlaylistKeys_preventCrossPlaylistNameCollisionsAndPreserveLegacy() {
        val map = LinkedHashMap<String, Int>()
        val sonyJio = ch("Sony SAB HD", tvgId = "100")
        val sonyAirtel = ch("Sony SAB HD", tvgId = "100")

        // Simulate existing 2-part legacy entry from initial jio_remote release
        map[ChannelNumberStore.buildChannelKey(sonyJio, null)] = 1

        // Legacy key resolves for jio_remote, but does NOT leak to airtel
        assertEquals(1, ChannelNumberStore.getNumber(sonyJio, map, "jio_remote"))
        assertNull(ChannelNumberStore.getNumber(sonyAirtel, map, "airtel"))

        // Assign #51 specifically to Sony SAB HD in airtel: both co-exist safely
        ChannelNumberStore.assignNumberInMap(map, sonyAirtel, 51, "airtel")
        assertEquals(1, ChannelNumberStore.getNumber(sonyJio, map, "jio_remote"))
        assertEquals(51, ChannelNumberStore.getNumber(sonyAirtel, map, "airtel"))
    }

    @Test
    fun assignNumberInMap_enforcesGlobalUniquenessAcrossAllPlaylistsAndRange() {
        val map = LinkedHashMap<String, Int>()
        val jioChannel = ch("Sony MAX HD", tvgId = "100")
        val movieChannel = ch("Dhoom (2004)", tvgId = "200")

        assertNull(ChannelNumberStore.assignNumberInMap(map, jioChannel, 101, "jio"))
        assertEquals(101, ChannelNumberStore.getNumber(jioChannel, map, "jio"))

        // Reassigning #101 to another playlist clears the previous owner globally
        val replaced = ChannelNumberStore.assignNumberInMap(map, movieChannel, 101, "movies")
        assertEquals(ChannelNumberStore.buildChannelKey(jioChannel, "jio"), replaced)
        assertNull(ChannelNumberStore.getNumber(jioChannel, map, "jio"))
        assertEquals(101, ChannelNumberStore.getNumber(movieChannel, map, "movies"))

        for (invalid in listOf(0, -5, 10000)) {
            try {
                ChannelNumberStore.assignNumberInMap(map, jioChannel, invalid, "jio")
                fail("Expected IllegalArgumentException for $invalid")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun findChannelAcrossPlaylists_resolvesRightPlaylistAndChannel() {
        val map = LinkedHashMap<String, Int>()
        val aastha = ch("Aastha", tvgId = "300", url = "https://jio/aastha")
        val airtelMax = ch("Sony MAX HD", tvgId = "100", url = "https://airtel/max")
        val tarak = ch("TMKOC", tvgId = "900", url = "https://tarak/ep1")

        ChannelNumberStore.assignNumberInMap(map, aastha, 1, "jio")
        ChannelNumberStore.assignNumberInMap(map, airtelMax, 51, "airtel")
        ChannelNumberStore.assignNumberInMap(map, tarak, 200, "tarak")

        val playlists = mapOf(
            "jio" to listOf(aastha),
            "airtel" to listOf(airtelMax),
            "tarak" to listOf(tarak)
        )
        val order = listOf("jio", "airtel", "tarak")

        assertEquals("jio" to aastha, ChannelNumberStore.findChannelAcrossPlaylists(1, order, playlists, map))
        assertEquals("airtel" to airtelMax, ChannelNumberStore.findChannelAcrossPlaylists(51, order, playlists, map))
        assertEquals("tarak" to tarak, ChannelNumberStore.findChannelAcrossPlaylists(200, order, playlists, map))
        assertNull(ChannelNumberStore.findChannelAcrossPlaylists(999, order, playlists, map))
    }

    @Test
    fun lookup_survivesDynamicStreamUrlChangesAndClearsCleanly() {
        val map = LinkedHashMap<String, Int>()
        val original = ch("Aastha", tvgId = "300000", url = "https://cdn.jio.com/aastha?token=old")
        val refreshed = ch("Aastha", tvgId = "300000", url = "https://cdn.jio.com/aastha?token=new")

        ChannelNumberStore.assignNumberInMap(map, original, 1, "jio")
        assertEquals(1, ChannelNumberStore.getNumber(refreshed, map, "jio"))

        assertTrue(ChannelNumberStore.clearNumberInMap(map, refreshed, "jio"))
        assertNull(ChannelNumberStore.getNumber(refreshed, map, "jio"))
        assertFalse(ChannelNumberStore.clearNumberInMap(map, refreshed, "jio"))
    }

    @Test
    fun sortChannelsWithNumbersFirst_ordersNumberedAscendingThenOriginalUnassigned() {
        val map = LinkedHashMap<String, Int>()
        val c1 = ch("News 18", tvgId = "1")
        val c2 = ch("Sony MAX HD", tvgId = "2")
        val c3 = ch("Colors", tvgId = "3")
        val c4 = ch("Zee Cinema", tvgId = "4")
        val c5 = ch("Aastha", tvgId = "5")

        ChannelNumberStore.assignNumberInMap(map, c2, 10, "airtel")
        ChannelNumberStore.assignNumberInMap(map, c4, 2, "airtel")
        ChannelNumberStore.assignNumberInMap(map, c5, 1, "airtel")

        val sorted = ChannelNumberStore.sortChannelsWithNumbersFirst(listOf(c1, c2, c3, c4, c5), map, "airtel")
        assertEquals(listOf(c5, c4, c2, c1, c3), sorted)
        assertEquals(c2, ChannelNumberStore.findChannelByNumber(10, sorted, map, "airtel"))
        assertNull(ChannelNumberStore.findChannelByNumber(99, sorted, map, "airtel"))
        assertNull(ChannelNumberStore.findChannelByNumber(0, sorted, map, "airtel"))
    }

    @Test
    fun backupRoundTrip_preservesChannelNumberIntValues() {
        val map = LinkedHashMap<String, Int>()
        val sony = ch("Sony MAX HD", tvgId = "100")
        ChannelNumberStore.assignNumberInMap(map, sony, 101, "airtel")

        val json = BackupHelper.mapToBackupJson(map)
        val restored = BackupHelper.jsonToTypedValues(json, defaultIntToLong = false)
        assertEquals(101, restored[ChannelNumberStore.buildChannelKey(sony, "airtel")])
    }

    @Test
    fun tvFocusLinearLayoutManager_clampsBottomAndMovesDeterministically() {
        assertEquals(1, TvFocusLinearLayoutManager.resolveNextFocusPosition(0, View.FOCUS_DOWN, 5))
        assertEquals(4, TvFocusLinearLayoutManager.resolveNextFocusPosition(3, View.FOCUS_DOWN, 5))
        assertEquals(4, TvFocusLinearLayoutManager.resolveNextFocusPosition(4, View.FOCUS_DOWN, 5))

        assertEquals(3, TvFocusLinearLayoutManager.resolveNextFocusPosition(4, View.FOCUS_UP, 5))
        assertEquals(
            TvFocusLinearLayoutManager.LEAVE_LIST_UP,
            TvFocusLinearLayoutManager.resolveNextFocusPosition(0, View.FOCUS_UP, 5)
        )
        assertEquals(
            TvFocusLinearLayoutManager.LEAVE_LIST_UP,
            TvFocusLinearLayoutManager.resolveNextFocusPosition(0, View.FOCUS_DOWN, 0)
        )
    }

    @Test
    fun remoteNumberZapper_digitBufferAndConflictGuardsWorkCleanly() {
        assertEquals('0', RemoteNumberZapper.mapKeyCodeToDigitChar(KeyEvent.KEYCODE_0))
        assertEquals('9', RemoteNumberZapper.mapKeyCodeToDigitChar(KeyEvent.KEYCODE_NUMPAD_9))
        assertNull(RemoteNumberZapper.mapKeyCodeToDigitChar(KeyEvent.KEYCODE_DPAD_CENTER))

        assertEquals("", RemoteNumberZapper.appendDigitToBuffer("", '0'))
        assertEquals("1", RemoteNumberZapper.appendDigitToBuffer("", '1'))
        assertEquals("10", RemoteNumberZapper.appendDigitToBuffer("1", '0'))
        assertEquals("101", RemoteNumberZapper.appendDigitToBuffer("10", '1'))
        assertEquals("5", RemoteNumberZapper.appendDigitToBuffer("1234", '5'))

        assertTrue(RemoteNumberZapper.canInterceptRemoteDigits(null, isInPip = false, hasTargetPlaylist = true))
        assertFalse(RemoteNumberZapper.canInterceptRemoteDigits(null, isInPip = true, hasTargetPlaylist = true))
        assertFalse(RemoteNumberZapper.canInterceptRemoteDigits(null, isInPip = false, hasTargetPlaylist = false))

        val editTextClass = EditText::class.java
        assertTrue(View::class.java.isAssignableFrom(editTextClass))
    }

    @Test
    fun collectAllNumberedChannels_mergesAllPlaylistsSortedAcrossFullRangeWithout500Cap() {
        val map = LinkedHashMap<String, Int>()
        val sonySab = ch("Sony SAB HD", tvgId = "10", url = "https://jio/sab")
        val unassignedJio = ch("Unassigned Jio", tvgId = "11", url = "https://jio/unassigned")
        val stargold = ch("Star Gold HD", tvgId = "20", url = "https://movies/stargold")
        val abp = ch("ABP News", tvgId = "30", url = "https://news/abp")
        val discovery = ch("Discovery", tvgId = "40", url = "https://info/discovery")
        val colorsGujarati = ch("Colors Gujarati", tvgId = "50", url = "https://guj/colors")
        val sportsHigh = ch("Star Sports 1", tvgId = "60", url = "https://sports/ss1")
        val extraHigh = ch("Animal Planet", tvgId = "70", url = "https://info/animal")
        val unassignedOther = ch("Unassigned Movie", tvgId = "71", url = "https://movies/other")

        ChannelNumberStore.assignNumberInMap(map, extraHigh, 1250, "uncached_extra")
        ChannelNumberStore.assignNumberInMap(map, colorsGujarati, 405, "jio")
        ChannelNumberStore.assignNumberInMap(map, sonySab, 12, "jio")
        ChannelNumberStore.assignNumberInMap(map, abp, 201, "news")
        ChannelNumberStore.assignNumberInMap(map, sportsHigh, 650, "airtel")
        ChannelNumberStore.assignNumberInMap(map, stargold, 122, "movies")
        ChannelNumberStore.assignNumberInMap(map, discovery, 305, "info")

        val playlists = mapOf(
            "jio" to listOf(unassignedJio, colorsGujarati, sonySab),
            "movies" to listOf(stargold, unassignedOther),
            "news" to listOf(abp),
            "info" to listOf(discovery),
            "airtel" to listOf(sportsHigh),
            "uncached_extra" to listOf(extraHigh)
        )
        val order = listOf("jio", "movies", "news", "info", "airtel")

        val lineup = ChannelNumberStore.collectAllNumberedChannels(order, playlists, map)

        assertEquals(listOf(12, 122, 201, 305, 405, 650, 1250), lineup.map { it.number })
        assertEquals(
            listOf(sonySab, stargold, abp, discovery, colorsGujarati, sportsHigh, extraHigh),
            lineup.map { it.channel }
        )
        assertEquals(
            listOf("jio", "movies", "news", "info", "jio", "airtel", "uncached_extra"),
            lineup.map { it.playlistName }
        )
        assertFalse(lineup.any { it.channel == unassignedJio || it.channel == unassignedOther })
    }

    @Test
    fun formatChannelDisplayTitle_zeroPadsNumbersWithDoubleSpaceAndLeavesUnassignedPlain() {
        assertEquals("001", ChannelNumberStore.formatDisplayNumber(1))
        assertEquals("012", ChannelNumberStore.formatDisplayNumber(12))
        assertEquals("122", ChannelNumberStore.formatDisplayNumber(122))
        assertEquals("1250", ChannelNumberStore.formatDisplayNumber(1250))

        assertEquals("001  Sony SAB HD", ChannelNumberStore.formatChannelDisplayTitle("Sony SAB HD", 1))
        assertEquals("002  Sony SAB", ChannelNumberStore.formatChannelDisplayTitle("Sony SAB", 2))
        assertEquals("045  Colors", ChannelNumberStore.formatChannelDisplayTitle("Colors", 45))
        assertEquals("1250  Animal Planet", ChannelNumberStore.formatChannelDisplayTitle("Animal Planet", 1250))

        assertEquals("Aastha", ChannelNumberStore.formatChannelDisplayTitle("Aastha", null))
        assertEquals("Aastha", ChannelNumberStore.formatChannelDisplayTitle("Aastha", 0))
    }
}
