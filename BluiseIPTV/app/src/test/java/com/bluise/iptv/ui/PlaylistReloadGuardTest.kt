package com.bluise.iptv.ui

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture

class PlaylistReloadGuardTest {

    private val client = OkHttpClient()

    private fun newDummyCall(url: String) =
        client.newCall(Request.Builder().url(url).build())

    @Test
    fun beginNewGeneration_cancelsSupersededCallsAndRejectsStaleRegistrations() {
        val guard = PlaylistReloadGuard()

        val gen1 = guard.beginNewGeneration()
        val call1 = newDummyCall("https://example.com/p1.m3u")
        assertTrue(guard.isCurrent(gen1))
        assertTrue(guard.registerCall(gen1, call1))
        assertFalse(call1.isCanceled())

        val gen2 = guard.beginNewGeneration()
        assertFalse(guard.isCurrent(gen1))
        assertTrue(guard.isCurrent(gen2))
        assertTrue(call1.isCanceled())

        val staleCall = newDummyCall("https://example.com/stale.m3u")
        assertFalse(guard.registerCall(gen1, staleCall))
    }

    @Test
    fun cancelIfCurrent_onlyCancelsMatchingGenerationAndTrackedFutures() {
        val guard = PlaylistReloadGuard()

        val gen1 = guard.beginNewGeneration()
        val future1 = CompletableFuture<Unit>()
        guard.trackFuture(gen1, future1)

        val gen2 = guard.beginNewGeneration()
        assertTrue(future1.isCancelled)

        val call2 = newDummyCall("https://example.com/p2.m3u")
        val future2 = CompletableFuture<Unit>()
        assertTrue(guard.registerCall(gen2, call2))
        guard.trackFuture(gen2, future2)

        guard.cancelIfCurrent(gen1)
        assertFalse(call2.isCanceled())
        assertFalse(future2.isCancelled)

        guard.cancelIfCurrent(gen2)
        assertTrue(call2.isCanceled())
        assertTrue(future2.isCancelled)
    }
}
