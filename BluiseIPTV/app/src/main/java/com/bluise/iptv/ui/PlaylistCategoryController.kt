package com.bluise.iptv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.bluise.iptv.core.Channel
import com.bluise.iptv.core.ChannelNumberStore
import com.bluise.iptv.core.IptvParser
import com.bluise.iptv.core.PlayerEngine
import okhttp3.Protocol
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class PlaylistCategoryController(
    private val activity: Activity,
    private val executor: ExecutorService
) {
    val playlists = ArrayList<String>()
    val displayPlaylists = ArrayList<String>()
    val masterChannels = ArrayList<Channel>()
    val channelSourceMap = HashMap<String, String>()

    @Volatile
    var playlistChannelsCache: Map<String, List<Channel>> = emptyMap()
        private set

    val categoryMaps = linkedMapOf(
        "Movie" to LinkedHashSet<String>(),
        "Entertain" to LinkedHashSet<String>(),
        "Info" to LinkedHashSet<String>(),
        "News" to LinkedHashSet<String>(),
        "Gujarati" to LinkedHashSet<String>(),
        "Music" to LinkedHashSet<String>()
    )

    var dialogNameInput: EditText? = null
    var dialogUrlInput: EditText? = null

    private val reloadGuard = PlaylistReloadGuard()
    private val singleLoadGuard = PlaylistReloadGuard()
    private var reloadThread: Thread? = null
    private val isReloading = AtomicBoolean(false)

    fun loadSavedState() {
        loadSavedCategories()
        loadPlaylists()
    }

    private fun loadSavedCategories() {
        val categoryPrefs = activity.getSharedPreferences("iptv_categories", Context.MODE_PRIVATE)
        categoryMaps.keys.forEach { cat ->
            categoryMaps[cat]?.clear()
            val orderedJson = categoryPrefs.getString(cat + "_ordered", null)
            if (orderedJson != null) {
                runCatching {
                    val jsonArray = JSONArray(orderedJson)
                    for (i in 0 until jsonArray.length()) {
                        categoryMaps[cat]?.add(jsonArray.getString(i))
                    }
                }
            } else {
                val savedSet = categoryPrefs.getStringSet(cat, null)
                if (savedSet != null) categoryMaps[cat]?.addAll(savedSet)
            }
        }
    }

    fun saveCategories() {
        val prefs = activity.getSharedPreferences("iptv_categories", Context.MODE_PRIVATE).edit()
        categoryMaps.forEach { (cat, set) ->
            val jsonArray = JSONArray()
            for (item in set) jsonArray.put(item)
            prefs.putString(cat + "_ordered", jsonArray.toString())
        }
        prefs.apply()
    }

    fun loadPlaylists() {
        val prefs = activity.getSharedPreferences("iptv", Context.MODE_PRIVATE)
        playlists.clear()
        val orderedJson = prefs.getString("list_ordered", null)
        if (orderedJson != null) {
            runCatching {
                val jsonArray = JSONArray(orderedJson)
                for (i in 0 until jsonArray.length()) {
                    playlists.add(jsonArray.getString(i))
                }
            }
        } else {
            val s = prefs.getStringSet("list", null)
            if (s != null) playlists.addAll(s)
        }
        syncDisplayList()
    }

    fun savePlaylists(onUpdated: () -> Unit) {
        val prefs = activity.getSharedPreferences("iptv", Context.MODE_PRIVATE).edit()
        val jsonArray = JSONArray()
        for (item in playlists) jsonArray.put(item)
        prefs.putString("list_ordered", jsonArray.toString())
        prefs.apply()
        syncDisplayList()
        onUpdated()
    }

    fun syncDisplayList() {
        displayPlaylists.clear()
        displayPlaylists.addAll(playlists)
        val activeNames = playlists.map { it.substringBefore("|") }.toSet()
        playlistChannelsCache = playlistChannelsCache.filterKeys { it in activeNames }
    }

    fun getOrderedPlaylistNames(): List<String> =
        playlists.map { it.substringBefore("|") }.filter { it.isNotEmpty() }.distinct()

    fun hasAnyStreamPlaylist(): Boolean =
        playlists.any { !it.substringAfter("|", "").startsWith("app://") && it.isNotBlank() }

    fun findPlaylistUrlByName(name: String): String? =
        playlists.firstOrNull { it.substringBefore("|") == name }
            ?.substringAfter("|", "")
            ?.takeIf { it.isNotBlank() }

    fun isReloadingPlaylists(): Boolean = isReloading.get()

    fun getChannelsForPlaylist(playlistName: String?): List<Channel> {
        if (playlistName.isNullOrBlank()) return emptyList()
        return playlistChannelsCache[playlistName].orEmpty()
    }

    fun updatePlaylistCache(playlistName: String?, parsed: List<Channel>) {
        val cleanName = playlistName?.trim().orEmpty()
        if (cleanName.isEmpty()) return
        val updated = LinkedHashMap(playlistChannelsCache)
        updated[cleanName] = parsed.toList()
        playlistChannelsCache = updated
        parsed.forEach { ch ->
            if (ch.url.isNotEmpty()) {
                channelSourceMap[ch.url] = cleanName
            }
        }
    }

    fun resolveCategoryChannels(catName: String): List<Channel> {
        val catSet = categoryMaps[catName] ?: return emptyList()
        if (catSet.isEmpty() || masterChannels.isEmpty()) return emptyList()

        val byNameAndSource = HashMap<String, Channel>(masterChannels.size)
        val byNameOnly = HashMap<String, Channel>(masterChannels.size)
        for (ch in masterChannels) {
            val source = channelSourceMap[ch.url]
            if (source != null) {
                byNameAndSource.putIfAbsent("${ch.name}|$source", ch)
            }
            byNameOnly.putIfAbsent(ch.name, ch)
        }

        val catList = ArrayList<Channel>(catSet.size)
        for (entry in catSet) {
            val found = if (entry.contains("|")) {
                byNameAndSource[entry] ?: byNameOnly[entry.substringBefore("|")]
            } else {
                byNameOnly[entry]
            }
            if (found != null) catList.add(found)
        }
        return catList
    }

    fun cancelActiveLoads() {
        reloadThread?.interrupt()
        reloadGuard.cancelAll()
        singleLoadGuard.cancelAll()
        isReloading.set(false)
    }

    fun forceReloadAllPlaylists(onComplete: () -> Unit) {
        val playlistSnapshot = playlists.toList()
        if (playlistSnapshot.isEmpty()) return

        reloadThread?.interrupt()
        val generation = reloadGuard.beginNewGeneration()

        val latch = CountDownLatch(playlistSnapshot.size)
        val tempAllChannels = ArrayList<Channel>()
        val tempSourceMap = HashMap<String, String>()
        val tempByPlaylist = LinkedHashMap<String, ArrayList<Channel>>()
        val isStaleOrInterrupted: () -> Boolean = {
            !reloadGuard.isCurrent(generation) || Thread.currentThread().isInterrupted
        }

        for (playlist in playlistSnapshot) {
            val future = executor.submit {
                try {
                    if (isStaleOrInterrupted()) return@submit
                    val playlistName = playlist.substringBefore("|")
                    val urlStr = playlist.substringAfter("|", "")

                    val parsed = parsePlaylistSource(urlStr, reloadGuard, generation, isStaleOrInterrupted)
                    if (isStaleOrInterrupted()) return@submit

                    synchronized(tempAllChannels) {
                        if (isStaleOrInterrupted()) return@synchronized
                        tempAllChannels.addAll(parsed)
                        if (playlistName.isNotEmpty() && !urlStr.startsWith("app://")) {
                            tempByPlaylist.getOrPut(playlistName) { ArrayList() }.addAll(parsed)
                        }
                        parsed.forEach { ch ->
                            if (ch.url.isNotEmpty()) {
                                tempSourceMap[ch.url] = playlistName
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }
            reloadGuard.trackFuture(generation, future)
        }

        reloadThread = Thread {
            isReloading.set(true)
            try {
                val completed = latch.await(60, TimeUnit.SECONDS)
                if (!completed) {
                    reloadGuard.cancelIfCurrent(generation)
                }
                if (reloadGuard.isCurrent(generation) && !Thread.currentThread().isInterrupted) {
                    activity.runOnUiThread {
                        if (!reloadGuard.isCurrent(generation)) return@runOnUiThread
                        masterChannels.clear()
                        masterChannels.addAll(tempAllChannels)
                        channelSourceMap.clear()
                        channelSourceMap.putAll(tempSourceMap)
                        playlistChannelsCache = tempByPlaylist.mapValues { it.value.toList() }
                        onComplete()
                    }
                }
            } catch (_: InterruptedException) {
            } catch (_: Exception) {
                if (reloadGuard.isCurrent(generation)) {
                    activity.runOnUiThread {
                        if (reloadGuard.isCurrent(generation)) onComplete()
                    }
                }
            } finally {
                reloadGuard.releaseGeneration(generation)
                if (reloadGuard.isCurrent(generation)) {
                    isReloading.compareAndSet(true, false)
                }
            }
        }.also { it.start() }
    }

    fun loadSinglePlaylist(
        m3uUrl: String,
        onResult: (List<Channel>) -> Unit
    ) {
        val generation = singleLoadGuard.beginNewGeneration()
        val isStaleOrInterrupted: () -> Boolean = {
            !singleLoadGuard.isCurrent(generation) || Thread.currentThread().isInterrupted
        }

        val future = executor.submit {
            try {
                if (isStaleOrInterrupted()) return@submit
                val newChannels = parsePlaylistSource(m3uUrl, singleLoadGuard, generation, isStaleOrInterrupted)
                if (isStaleOrInterrupted()) return@submit
                activity.runOnUiThread {
                    if (singleLoadGuard.isCurrent(generation)) {
                        onResult(newChannels)
                    }
                }
            } catch (e: Exception) {
                if (!isStaleOrInterrupted()) {
                    e.printStackTrace()
                }
            } finally {
                singleLoadGuard.releaseGeneration(generation)
            }
        }
        singleLoadGuard.trackFuture(generation, future)
    }

    private fun parsePlaylistSource(
        urlStr: String,
        guard: PlaylistReloadGuard,
        generation: Int,
        isCancelled: () -> Boolean
    ): ArrayList<Channel> {
        if (urlStr.startsWith("app://") || isCancelled()) return ArrayList()
        return try {
            if (urlStr.startsWith("content://")) {
                val uri = Uri.parse(urlStr)
                val inputStream =
                    activity.contentResolver.openInputStream(uri) ?: throw Exception("Cannot open file")
                inputStream.use { IptvParser().parse(it) }
            } else {
                PlayerEngine.configureDohFromPrefs(activity)
                val requestBuilder = Request.Builder()
                    .url(urlStr)
                    .header("User-Agent", "Mozilla/5.0")

                if (Uri.parse(urlStr).host?.endsWith("ngrok-free.dev", ignoreCase = true) == true) {
                    requestBuilder.header("ngrok-skip-browser-warning", "1")
                }

                val client = PlayerEngine.okHttpClient.newBuilder()
                    .protocols(listOf(Protocol.HTTP_1_1))
                    .build()
                val call = client.newCall(requestBuilder.build())
                if (!guard.registerCall(generation, call)) {
                    call.cancel()
                    return ArrayList()
                }
                try {
                    if (isCancelled()) {
                        call.cancel()
                        return ArrayList()
                    }
                    call.execute().use { resp ->
                        val inputStream = resp.body?.byteStream() ?: throw Exception("Empty body")
                        IptvParser().parse(inputStream)
                    }
                } finally {
                    guard.unregisterCall(call)
                }
            }
        } catch (e: Exception) {
            if (!isCancelled()) {
                e.printStackTrace()
            }
            ArrayList()
        }
    }

    fun showAddPlaylistDialog(
        onBrowseFile: () -> Unit,
        onSaved: () -> Unit
    ) {
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 40, 50, 10)
        }

        dialogNameInput = EditText(activity).apply { hint = "Playlist Name" }
        dialogUrlInput = EditText(activity).apply { hint = "URL or Local File Path" }

        val btnBrowse = Button(activity).apply {
            text = "  BROWSE LOCAL FILE (.m3u)"
            setBackgroundColor(Color.parseColor("#444444"))
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 20, 0, 20) }
            setOnClickListener { onBrowseFile() }
        }

        layout.addView(dialogNameInput)
        layout.addView(dialogUrlInput)
        layout.addView(btnBrowse)

        AlertDialog.Builder(activity)
            .setTitle("Add Playlist")
            .setView(layout)
            .setPositiveButton("Add") { _, _ ->
                val n = dialogNameInput?.text.toString().trim()
                val u = dialogUrlInput?.text.toString().trim()
                if (n.isNotEmpty() && u.isNotEmpty()) {
                    playlists.add("$n|$u")
                    savePlaylists(onSaved)
                }
            }
            .setNegativeButton("Cancel", null)
            .setNeutralButton("ADD APP") { _, _ -> openAppPicker(onSaved) }
            .show()
    }

    private fun openAppPicker(onSaved: () -> Unit) {
        val pm = activity.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val installedApps = pm.queryIntentActivities(mainIntent, 0)
        installedApps.sortBy { it.loadLabel(pm).toString().lowercase() }
        val appNames = installedApps.map { it.loadLabel(pm).toString() }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Select App to Add")
            .setItems(appNames) { _, which ->
                val selectedApp = installedApps[which]
                val appName = selectedApp.loadLabel(pm).toString()
                val packageName = selectedApp.activityInfo.packageName
                playlists.add("$appName|app://$packageName")
                savePlaylists(onSaved)
                Toast.makeText(activity, "$appName added successfully!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showPlaylistOptions(p: Int, onSaved: () -> Unit) {
        val options = arrayOf("Rename", "Edit URL", "Delete")
        AlertDialog.Builder(activity)
            .setTitle("Choose Option")
            .setItems(options) { _, w ->
                when (w) {
                    0 -> showRenameDialog(p, onSaved)
                    1 -> showEditUrlDialog(p, onSaved)
                    2 -> {
                        playlists.removeAt(p)
                        savePlaylists(onSaved)
                    }
                }
            }
            .show()
    }

    private fun showRenameDialog(p: Int, onSaved: () -> Unit) {
        val parts = playlists[p].split("|")
        val currentName = parts[0]
        val currentUrl = if (parts.size > 1) parts.drop(1).joinToString("|") else ""
        val input = EditText(activity).apply { setText(currentName) }

        AlertDialog.Builder(activity)
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    playlists[p] = "$newName|$currentUrl"
                    savePlaylists(onSaved)
                }
            }
            .show()
    }

    private fun showEditUrlDialog(p: Int, onSaved: () -> Unit) {
        val parts = playlists[p].split("|")
        val currentName = parts[0]
        val currentUrl = if (parts.size > 1) parts.drop(1).joinToString("|") else ""

        val input = EditText(activity).apply {
            setText(currentUrl)
            hint = "Enter New URL"
        }

        AlertDialog.Builder(activity)
            .setTitle("Edit URL for: $currentName")
            .setView(input)
            .setPositiveButton("Update") { _, _ ->
                val newUrl = input.text.toString().trim()
                if (newUrl.isNotEmpty()) {
                    if (currentName.isNotEmpty()) {
                        val updated = LinkedHashMap(playlistChannelsCache)
                        updated.remove(currentName)
                        playlistChannelsCache = updated
                    }
                    playlists[p] = "$currentName|$newUrl"
                    savePlaylists(onSaved)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showAddToCategoryDialog(channel: Channel) {
        val cats = categoryMaps.keys.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("Add to Category")
            .setItems(cats) { _, which ->
                val selectedCat = cats[which]
                val source = channelSourceMap[channel.url] ?: "Unknown"
                val uniqueId = "${channel.name}|$source"
                categoryMaps[selectedCat]?.add(uniqueId)
                saveCategories()
                Toast.makeText(activity, "Added to $selectedCat", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    fun showCategoryOptions(
        catName: String,
        channel: Channel,
        onRefreshCategory: (String) -> Unit
    ) {
        val options = arrayOf("Move to Top", "Move to Bottom", "Remove")
        AlertDialog.Builder(activity)
            .setTitle(channel.name)
            .setItems(options) { _, which ->
                val set = categoryMaps[catName] ?: return@setItems
                val source = channelSourceMap[channel.url] ?: "Unknown"
                val uniqueId = "${channel.name}|$source"
                val targetId = if (set.contains(uniqueId)) uniqueId else channel.name

                when (which) {
                    0 -> {
                        set.remove(targetId)
                        val newList = LinkedHashSet<String>()
                        newList.add(targetId)
                        newList.addAll(set)
                        categoryMaps[catName] = newList
                    }
                    1 -> {
                        set.remove(targetId)
                        set.add(targetId)
                    }
                    2 -> set.remove(targetId)
                }
                saveCategories()
                onRefreshCategory(catName)
            }
            .show()
    }

    fun shutdown() {
        cancelActiveLoads()
    }
}
