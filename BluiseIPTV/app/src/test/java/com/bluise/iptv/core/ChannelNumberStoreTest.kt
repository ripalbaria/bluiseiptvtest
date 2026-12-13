package com.bluise.iptv.core

import android.view.KeyEvent
import android.view.View
import android.widget.EditText
import com.bluise.iptv.ui.RemoteNumberZapper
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
    fun isTargetPlaylist_matchesExactCaseSensitiveJioRemoteOnly() {
        assertTrue(ChannelNumberStore.isTargetPlaylist("jio_remote"))
        assertFalse(ChannelNumberStore.isTargetPlaylist("jio"))
        assertFalse(ChannelNumberStore.isTargetPlaylist("JIO_REMOTE"))
        assertFalse(ChannelNumberStore.isTargetPlaylist("Jio_Remote"))
        assertFalse(ChannelNumberStore.isTargetPlaylist("jio_remote "))
        assertFalse(ChannelNumberStore.isTargetPlaylist("jiotvmobile_catchup"))
        assertFalse(ChannelNumberStore.isTargetPlaylist(""))
        assertFalse(ChannelNumberStore.isTargetPlaylist(null))
    }

    @Test
    fun assignNumberInMap_preventsDuplicateCollisionsAndValidatesRange() {
        val map = LinkedHashMap<String, Int>()
        val sony = ch("Sony MAX HD", tvgId = "100")
        val zee = ch("Zee Cinema", tvgId = "200")

        assertNull(ChannelNumberStore.assignNumberInMap(map, sony, 101))
        assertEquals(101, ChannelNumberStore.getNumber(sony, map))

        val replaced = ChannelNumberStore.assignNumberInMap(map, zee, 101)
        assertEquals(ChannelNumberStore.buildChannelKey(sony), replaced)
        assertNull(ChannelNumberStore.getNumber(sony, map))
        assertEquals(101, ChannelNumberStore.getNumber(zee, map))

        for (invalid in listOf(0, -5, 10000)) {
            try {
                ChannelNumberStore.assignNumberInMap(map, sony, invalid)
                fail("Expected IllegalArgumentException for $invalid")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test
    fun lookup_survivesDynamicStreamUrlChangesAndClearsCleanly() {
        val map = LinkedHashMap<String, Int>()
        val original = ch("Aastha", tvgId = "300000", url = "https://cdn.jio.com/aastha?token=old")
        val refreshed = ch("Aastha", tvgId = "300000", url = "https://cdn.jio.com/aastha?token=new")

        ChannelNumberStore.assignNumberInMap(map, original, 1)
        assertEquals(1, ChannelNumberStore.getNumber(refreshed, map))

        assertTrue(ChannelNumberStore.clearNumberInMap(map, refreshed))
        assertNull(ChannelNumberStore.getNumber(refreshed, map))
        assertFalse(ChannelNumberStore.clearNumberInMap(map, refreshed))
    }

    @Test
    fun sortChannelsWithNumbersFirst_ordersNumberedAscendingThenOriginalUnassigned() {
        val map = LinkedHashMap<String, Int>()
        val c1 = ch("News 18", tvgId = "1")
        val c2 = ch("Sony MAX HD", tvgId = "2")
        val c3 = ch("Colors", tvgId = "3")
        val c4 = ch("Zee Cinema", tvgId = "4")
        val c5 = ch("Aastha", tvgId = "5")

        ChannelNumberStore.assignNumberInMap(map, c2, 10)
        ChannelNumberStore.assignNumberInMap(map, c4, 2)
        ChannelNumberStore.assignNumberInMap(map, c5, 1)

        val sorted = ChannelNumberStore.sortChannelsWithNumbersFirst(listOf(c1, c2, c3, c4, c5), map)
        assertEquals(listOf(c5, c4, c2, c1, c3), sorted)
        assertEquals(c2, ChannelNumberStore.findChannelByNumber(10, sorted, map))
        assertNull(ChannelNumberStore.findChannelByNumber(99, sorted, map))
        assertNull(ChannelNumberStore.findChannelByNumber(0, sorted, map))
    }

    @Test
    fun backupRoundTrip_preservesChannelNumberIntValues() {
        val map = LinkedHashMap<String, Int>()
        val sony = ch("Sony MAX HD", tvgId = "100")
        ChannelNumberStore.assignNumberInMap(map, sony, 101)

        val json = BackupHelper.mapToBackupJson(map)
        val restored = BackupHelper.jsonToTypedValues(json, defaultIntToLong = false)
        assertEquals(101, restored[ChannelNumberStore.buildChannelKey(sony)])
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
}
