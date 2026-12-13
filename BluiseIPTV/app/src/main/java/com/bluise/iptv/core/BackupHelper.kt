package com.bluise.iptv.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter

object BackupHelper {

    internal const val KEY_TYPES = "__types"

    // TARGETED BACKUP: Saves playlists, categories, settings, and per-channel audio sync
    fun backupData(context: Context, uri: Uri) {
        try {
            val masterJson = JSONObject()

            val playlistPrefs = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)
            if (playlistPrefs.all.isNotEmpty()) {
                masterJson.put("iptv", prefsToJson(playlistPrefs))
            }

            val catPrefs = context.getSharedPreferences("iptv_categories", Context.MODE_PRIVATE)
            if (catPrefs.all.isNotEmpty()) {
                masterJson.put("iptv_categories", prefsToJson(catPrefs))
            }

            val settingsPrefs = context.getSharedPreferences("iptv_settings", Context.MODE_PRIVATE)
            if (settingsPrefs.all.isNotEmpty()) {
                masterJson.put("iptv_settings", prefsToJson(settingsPrefs))
            }

            val syncPrefs = context.getSharedPreferences(PlayerEngine.PREFS_AUDIO_SYNC, Context.MODE_PRIVATE)
            if (syncPrefs.all.isNotEmpty()) {
                masterJson.put("iptv_audio_sync", prefsToJson(syncPrefs))
            }

            val channelNumPrefs = context.getSharedPreferences(
                ChannelNumberStore.PREFS_CHANNEL_NUMBERS,
                Context.MODE_PRIVATE
            )
            if (channelNumPrefs.all.isNotEmpty()) {
                masterJson.put(ChannelNumberStore.PREFS_CHANNEL_NUMBERS, prefsToJson(channelNumPrefs))
            }

            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                OutputStreamWriter(outputStream).use { writer ->
                    writer.write(masterJson.toString())
                }
            }

            Toast.makeText(context, "Backup Successful! Saved Playlists & Tabs.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(context, "Backup Failed: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // TARGETED RESTORE
    fun restoreData(context: Context, uri: Uri): Boolean {
        return try {
            val text = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                BufferedReader(InputStreamReader(inputStream)).use { reader ->
                    reader.readText()
                }
            } ?: return false

            val masterJson = JSONObject(text)

            if (masterJson.has("iptv")) {
                val prefs = context.getSharedPreferences("iptv", Context.MODE_PRIVATE)
                jsonToPrefs(prefs, masterJson.getJSONObject("iptv"), defaultIntToLong = false)
            }

            if (masterJson.has("iptv_categories")) {
                val prefs = context.getSharedPreferences("iptv_categories", Context.MODE_PRIVATE)
                jsonToPrefs(prefs, masterJson.getJSONObject("iptv_categories"), defaultIntToLong = false)
            }

            if (masterJson.has("iptv_settings")) {
                val prefs = context.getSharedPreferences("iptv_settings", Context.MODE_PRIVATE)
                jsonToPrefs(prefs, masterJson.getJSONObject("iptv_settings"), defaultIntToLong = false)
            }

            if (masterJson.has("iptv_audio_sync")) {
                val prefs = context.getSharedPreferences(PlayerEngine.PREFS_AUDIO_SYNC, Context.MODE_PRIVATE)
                jsonToPrefs(prefs, masterJson.getJSONObject("iptv_audio_sync"), defaultIntToLong = true)
            }

            if (masterJson.has(ChannelNumberStore.PREFS_CHANNEL_NUMBERS)) {
                val prefs = context.getSharedPreferences(
                    ChannelNumberStore.PREFS_CHANNEL_NUMBERS,
                    Context.MODE_PRIVATE
                )
                jsonToPrefs(
                    prefs,
                    masterJson.getJSONObject(ChannelNumberStore.PREFS_CHANNEL_NUMBERS),
                    defaultIntToLong = false
                )
            }

            Toast.makeText(context, "Restore Complete! Restarting...", Toast.LENGTH_LONG).show()
            true
        } catch (e: Exception) {
            e.printStackTrace()
            Toast.makeText(context, "Invalid Backup File!", Toast.LENGTH_LONG).show()
            false
        }
    }

    internal fun prefsToJson(prefs: SharedPreferences): JSONObject = mapToBackupJson(prefs.all)

    internal fun mapToBackupJson(entries: Map<String, Any?>): JSONObject {
        val jsonObject = JSONObject()
        val typesObject = JSONObject()
        for ((key, value) in entries) {
            if (key == KEY_TYPES) continue
            when (value) {
                is Boolean -> {
                    jsonObject.put(key, value)
                    typesObject.put(key, "Boolean")
                }
                is Float -> {
                    jsonObject.put(key, value.toDouble())
                    typesObject.put(key, "Float")
                }
                is Int -> {
                    jsonObject.put(key, value)
                    typesObject.put(key, "Int")
                }
                is Long -> {
                    jsonObject.put(key, value)
                    typesObject.put(key, "Long")
                }
                is String -> {
                    jsonObject.put(key, value)
                    typesObject.put(key, "String")
                }
                is Set<*> -> {
                    val jsonArray = JSONArray()
                    for (item in value) jsonArray.put(item.toString())
                    jsonObject.put(key, jsonArray)
                    typesObject.put(key, "StringSet")
                }
            }
        }
        if (typesObject.length() > 0) {
            jsonObject.put(KEY_TYPES, typesObject)
        }
        return jsonObject
    }

    internal fun jsonToTypedValues(
        jsonObject: JSONObject,
        defaultIntToLong: Boolean = false
    ): Map<String, Any> {
        val result = LinkedHashMap<String, Any>()
        val typesObject = jsonObject.optJSONObject(KEY_TYPES)
        val keys = jsonObject.keys()

        while (keys.hasNext()) {
            val key = keys.next()
            if (key == KEY_TYPES) continue
            val value = jsonObject.get(key)
            val declaredType = typesObject?.optString(key, "") ?: ""

            val resolved: Any? = when (declaredType) {
                "Boolean" -> value as? Boolean ?: value.toString().toBooleanStrictOrNull()
                "Int" -> (value as? Number)?.toInt() ?: value.toString().toIntOrNull()
                "Long" -> (value as? Number)?.toLong() ?: value.toString().toLongOrNull()
                "Float" -> (value as? Number)?.toFloat() ?: value.toString().toFloatOrNull()
                "String" -> value.toString()
                "StringSet" -> parseStringSet(value as? JSONArray)
                else -> when (value) {
                    is Boolean -> value
                    is Long -> value
                    is Int -> if (defaultIntToLong) value.toLong() else value
                    is Number -> if (defaultIntToLong) value.toLong() else value.toFloat()
                    is String -> value
                    is JSONArray -> parseStringSet(value)
                    else -> null
                }
            }

            if (resolved != null) {
                result[key] = resolved
            }
        }
        return result
    }

    private fun parseStringSet(array: JSONArray?): Set<String>? {
        if (array == null) return null
        val set = HashSet<String>(array.length())
        for (i in 0 until array.length()) {
            set.add(array.getString(i))
        }
        return set
    }

    private fun jsonToPrefs(
        prefs: SharedPreferences,
        jsonObject: JSONObject,
        defaultIntToLong: Boolean
    ) {
        val editor = prefs.edit()
        editor.clear()

        val typedValues = jsonToTypedValues(jsonObject, defaultIntToLong)
        for ((key, value) in typedValues) {
            when (value) {
                is Boolean -> editor.putBoolean(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Float -> editor.putFloat(key, value)
                is String -> editor.putString(key, value)
                is Set<*> -> {
                    @Suppress("UNCHECKED_CAST")
                    editor.putStringSet(key, value as Set<String>)
                }
            }
        }
        editor.apply()
    }
}
