package com.bluise.iptv.ui

import okhttp3.Call
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates generation-based cancellation for concurrent playlist loads and reloads.
 * Starting a new generation supersedes older work and cancels any in-flight HTTP calls and futures.
 */
internal class PlaylistReloadGuard {

    private val generation = AtomicInteger(0)
    private val activeCalls = HashSet<Call>()
    private val trackedFutures = HashMap<Int, MutableList<Future<*>>>()

    fun isCurrent(gen: Int): Boolean = generation.get() == gen

    fun beginNewGeneration(): Int {
        val nextGen = generation.incrementAndGet()
        cancelFuturesBefore(nextGen)
        cancelActiveCalls()
        return nextGen
    }

    fun trackFuture(gen: Int, future: Future<*>) {
        if (!isCurrent(gen)) {
            future.cancel(true)
            return
        }
        var shouldCancel = false
        synchronized(trackedFutures) {
            if (!isCurrent(gen)) {
                shouldCancel = true
            } else {
                val list = trackedFutures.getOrPut(gen) { ArrayList() }
                list.add(future)
            }
        }
        if (shouldCancel) {
            future.cancel(true)
        }
    }

    fun releaseGeneration(gen: Int) {
        synchronized(trackedFutures) {
            trackedFutures.remove(gen)
        }
    }

    fun registerCall(gen: Int, call: Call): Boolean {
        synchronized(activeCalls) {
            if (!isCurrent(gen)) {
                return false
            }
            activeCalls.add(call)
            return true
        }
    }

    fun unregisterCall(call: Call) {
        synchronized(activeCalls) {
            activeCalls.remove(call)
        }
    }

    fun cancelIfCurrent(gen: Int) {
        if (!isCurrent(gen)) return
        cancelFuturesFor(gen)
        if (isCurrent(gen)) {
            cancelActiveCalls()
        }
    }

    fun cancelAll() {
        val nextGen = generation.incrementAndGet()
        cancelFuturesBefore(nextGen)
        cancelActiveCalls()
    }

    private fun cancelFuturesBefore(gen: Int) {
        val toCancel = ArrayList<Future<*>>()
        synchronized(trackedFutures) {
            val iter = trackedFutures.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (entry.key < gen) {
                    toCancel.addAll(entry.value)
                    iter.remove()
                }
            }
        }
        toCancel.forEach { runCatching { it.cancel(true) } }
    }

    private fun cancelFuturesFor(gen: Int) {
        val toCancel = synchronized(trackedFutures) {
            trackedFutures.remove(gen)?.toList() ?: emptyList()
        }
        toCancel.forEach { runCatching { it.cancel(true) } }
    }

    private fun cancelActiveCalls() {
        val snapshot = synchronized(activeCalls) {
            val copy = activeCalls.toList()
            activeCalls.clear()
            copy
        }
        snapshot.forEach { runCatching { it.cancel() } }
    }
}
