package com.abhi.ganasuno.data

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal object MusicRecommendations {
    private data class Entry(val songs: List<Song>, val expires: Long)
    private val cache = object : LinkedHashMap<Pair<String, Int>, Entry>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, Int>, Entry>) = size > 24
    }
    private val requests = Semaphore(3)
    private const val CACHE_MS = 30 * 60_000L
    private const val EMPTY_CACHE_MS = 60_000L

    suspend fun fetch(queries: List<String>, limit: Int): List<Song> = coroutineScope {
        queries.distinct().take(3).map { query ->
            async {
                val key = query to limit
                val existing = synchronized(cache) { cache[key]?.takeIf { it.expires > SystemClock.elapsedRealtime() } }
                if (existing != null) return@async existing.songs
                requests.withPermit {
                    try {
                        YtApi.searchSongsAsync(query, limit).also { songs ->
                            val expiry = SystemClock.elapsedRealtime() + if (songs.isEmpty()) EMPTY_CACHE_MS else CACHE_MS
                            synchronized(cache) { cache[key] = Entry(songs, expiry) }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        synchronized(cache) { cache[key] = Entry(emptyList(), SystemClock.elapsedRealtime() + EMPTY_CACHE_MS) }
                        emptyList()
                    }
                }
            }
        }.awaitAll().flatten().distinctBy { it.id }
    }
}
