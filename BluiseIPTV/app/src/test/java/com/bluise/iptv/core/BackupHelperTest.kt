package com.bluise.iptv.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupHelperTest {

    @Test
    fun mapToBackupJson_and_jsonToTypedValues_preserveExactPreferenceTypes() {
        val original = mapOf<String, Any?>(
            "sync_negative_small" to -350L,
            "sync_positive_large" to 9_876_543_210_123L,
            "video_mode" to 2,
            "doh_provider" to 1,
            "speed_factor" to 1.5f,
            "epg_enabled" to true,
            "epg_url" to "https://guide.example.com/xmltv.xml",
            "saved_playlists" to linkedSetOf("Main|https://example.com/a.m3u8", "Kids|https://example.com/b.m3u")
        )

        val serialized = BackupHelper.mapToBackupJson(original).toString()
        val parsed = BackupHelper.jsonToTypedValues(JSONObject(serialized))

        assertFalse(parsed.containsKey("__types"))
        assertEquals(-350L, parsed["sync_negative_small"])
        assertTrue(parsed["sync_negative_small"] is Long)
        assertEquals(9_876_543_210_123L, parsed["sync_positive_large"])
        assertTrue(parsed["sync_positive_large"] is Long)

        assertEquals(2, parsed["video_mode"])
        assertTrue(parsed["video_mode"] is Int)
        assertEquals(1, parsed["doh_provider"])
        assertTrue(parsed["doh_provider"] is Int)

        assertTrue(parsed["speed_factor"] is Float)
        assertEquals(1.5f, parsed["speed_factor"] as Float, 0.0001f)

        assertEquals(true, parsed["epg_enabled"])
        assertEquals("https://guide.example.com/xmltv.xml", parsed["epg_url"])
        assertEquals(
            setOf("Main|https://example.com/a.m3u8", "Kids|https://example.com/b.m3u"),
            parsed["saved_playlists"]
        )
    }

    @Test
    fun jsonToTypedValues_legacyAudioSyncBackup_defaultsNumbersToLongWhenRequested() {
        val legacySyncJson = JSONObject(
            """
            {
              "id:sony_max|Sony MAX HD": -250,
              "name:music_india": 400.0
            }
            """.trimIndent()
        )

        val restoredAsLong = BackupHelper.jsonToTypedValues(legacySyncJson, defaultIntToLong = true)
        assertTrue(restoredAsLong["id:sony_max|Sony MAX HD"] is Long)
        assertEquals(-250L, restoredAsLong["id:sony_max|Sony MAX HD"])
        assertTrue(restoredAsLong["name:music_india"] is Long)
        assertEquals(400L, restoredAsLong["name:music_india"])

        val restoredDefault = BackupHelper.jsonToTypedValues(legacySyncJson, defaultIntToLong = false)
        assertTrue(restoredDefault["id:sony_max|Sony MAX HD"] is Int)
        assertEquals(-250, restoredDefault["id:sony_max|Sony MAX HD"])
        assertTrue(restoredDefault["name:music_india"] is Float)
    }
}
