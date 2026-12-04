package com.abhi.ganasuno.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.Locale

internal object ArtistCatalogue {
    private val popularNames = listOf(
        "Arijit Singh", "Diljit Dosanjh", "Shreya Ghoshal", "Karan Aujla",
        "A. R. Rahman", "Sonu Nigam", "Taylor Swift", "The Weeknd",
    )
    private val cache = object : LinkedHashMap<String, List<MusicArtist>>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MusicArtist>>) = size > 32
    }
    private val requests = Semaphore(3)

    suspend fun search(query: String): List<MusicArtist> {
        val key = query.trim().lowercase(Locale.ROOT)
        synchronized(cache) { cache[key] }?.let { return it }
        return requests.withPermit {
            synchronized(cache) { cache[key] } ?: YtApi.searchArtists(query.trim()).also {
                synchronized(cache) { cache[key] = it }
            }
        }
    }

    suspend fun popular(context: Context, online: Boolean): List<MusicArtist> = coroutineScope {
        val storage = context.getSharedPreferences("public_artist_catalogue", Context.MODE_PRIVATE)
        val cached = runCatching {
            val rows = JSONArray(storage.getString("popular", "[]"))
            (0 until rows.length()).map { index ->
                val row = rows.getJSONObject(index)
                MusicArtist(row.getString("id"), row.getString("name"), row.getString("photoURL"))
            }.filter(MusicArtist::valid).distinctBy { it.id }
        }.getOrDefault(emptyList())
        if (cached.isNotEmpty() && (!online || System.currentTimeMillis() - storage.getLong("fetchedAt", 0) < 86_400_000L)) {
            return@coroutineScope cached
        }
        if (!online) error("Offline")
        val fresh = popularNames.map { name ->
            async {
                try {
                    search(name).firstOrNull { normalize(it.name) == normalize(name) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            }
        }.awaitAll().filterNotNull().distinctBy { it.id }
        if (fresh.size >= ArtistSelection.MIN && fresh.size >= cached.size) {
            val rows = JSONArray(fresh.map { artist ->
                JSONObject(mapOf("id" to artist.id, "name" to artist.name, "photoURL" to artist.photoURL))
            })
            storage.edit().putString("popular", rows.toString())
                .putLong("fetchedAt", System.currentTimeMillis()).apply()
        }
        val best = if (fresh.size >= cached.size) fresh else cached
        check(best.isNotEmpty()) { "Artist catalogue unavailable" }
        best
    }

    private fun normalize(name: String) = name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
}
