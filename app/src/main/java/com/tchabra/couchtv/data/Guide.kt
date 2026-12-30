package com.tchabra.couchtv.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Now / next program info per live channel, shared by every screen.
 * Fetched lazily as channels appear, a few at a time, and kept for five minutes.
 * Use from the main thread.
 */
object Guide {
    private const val TTL_MS = 5 * 60_000L

    private val cache = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, List<EpgEntry>>>()
    private val inFlight = HashMap<Int, Deferred<List<EpgEntry>>>()
    private val gate = Semaphore(4)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    fun cached(streamId: Int): List<EpgEntry>? {
        val hit = cache[streamId] ?: return null
        return if (System.currentTimeMillis() - hit.first < TTL_MS) hit.second else null
    }

    suspend fun get(streamId: Int): List<EpgEntry> {
        cached(streamId)?.let { return it }
        inFlight[streamId]?.let { return it.await() }
        val acc = Prefs.account ?: return emptyList()
        val job = scope.async(start = CoroutineStart.LAZY) {
            var failed = false
            val list = try {
                gate.withPermit { Xtream.shortEpg(acc, streamId, 8) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                emptyList()
            }
            // One that failed is asked for again in half a minute.
            cache[streamId] = (System.currentTimeMillis() - if (failed) TTL_MS - 30_000L else 0L) to list
            inFlight.remove(streamId)
            list
        }
        inFlight[streamId] = job
        return job.await()
    }

    fun current(list: List<EpgEntry>, now: Long = nowSeconds()): EpgEntry? =
        list.firstOrNull { it.start <= now && it.end > now }

    fun upcoming(list: List<EpgEntry>, now: Long = nowSeconds()): List<EpgEntry> {
        val cur = current(list, now)
        return list.filter { it !== cur && it.end > now && it.start >= (cur?.start ?: 0L) }
    }

    /** 0..1000 through the program. */
    fun progress(e: EpgEntry, now: Long = nowSeconds()): Int {
        val span = (e.end - e.start).coerceAtLeast(1)
        return (((now - e.start) * 1000) / span).toInt().coerceIn(0, 1000)
    }

    fun clear() {
        cache.clear()
    }
}
