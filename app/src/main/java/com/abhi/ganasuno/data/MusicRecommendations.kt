package com.abhi.ganasuno.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.SystemClock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal object MusicRecommendations {
    private data class Query(val owner: String?, val country: Int, val text: String, val limit: Int)
    private data class Cached(val songs: List<Song>, val expires: Long)
    private val cache = object : LinkedHashMap<Query, Cached>(24, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Query, Cached>) = size > 24
    }
    private val requests = Semaphore(3)
    private const val CACHE_MS = 30 * 60_000L
    private const val EMPTY_CACHE_MS = 60_000L

    suspend fun fetch(queries: List<String>, limit: Int): List<Song> = coroutineScope {
        queries.distinct().take(3).map { query ->
            async {
                val key = Query(LibraryStore.accountUid, LibraryStore.option("country"), query, limit)
                val existing = synchronized(cache) { cache[key]?.takeIf { it.expires > SystemClock.elapsedRealtime() } }
                if (existing != null) return@async existing.songs
                requests.withPermit {
                    try {
                        YtApi.searchSongsAsync(query, limit).also { songs ->
                            val expiry = SystemClock.elapsedRealtime() + if (songs.isEmpty()) EMPTY_CACHE_MS else CACHE_MS
                            synchronized(cache) { cache[key] = Cached(songs, expiry) }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }
        }.awaitAll().flatten().distinctBy { it.id }
    }

    fun online(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return manager.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    suspend fun similar(
        context: Context,
        seed: Song,
        source: String?,
        excluded: Set<String>,
        limit: Int,
        online: Boolean = online(context),
    ): List<Song> = withContext(Dispatchers.IO) {
        val owner = LibraryStore.accountUid
        if (seed.live || !LibraryStore.allowed(seed.id)) return@withContext emptyList()
        val model = SimilarSongs(seed, source)
        val albums = LibraryStore.albumTags()
        val remote = async {
            if (online && seed.localUri.isBlank()) fetch(model.queries(seed.id in albums), 30) else emptyList()
        }
        val playlists = LibraryStore.suggestionPlaylists()
        val history = LibraryStore.history(30)
        val favourites = LibraryStore.list("favorites")
        val zone = ZoneId.systemDefault()
        val days = history.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }
        val groups = playlists.map { list -> list.map(Song::artist) } + days.values.map { day -> day.map { it.song.artist } }
        val signals = SimilarSongs.Signals(
            relatedArtists = Batch17.related(seed.artist, groups).take(12),
            samePlaylist = playlists.filter { list -> list.any { it.id == seed.id } }.flatten().mapTo(hashSetOf()) { it.id },
            favourites = favourites.mapTo(hashSetOf()) { it.id },
            chosenArtists = MusicPreferences(context).cached(owner).map { it.name },
            recent = history.asReversed().asSequence().map { it.song.id }.distinct().take(10).toSet(),
            skips = LibraryStore.earlySkips(),
            language = Prefs.audioLang,
            albums = albums,
        )
        val saved = LibraryStore.list("local") + favourites + history.map { it.song } + playlists.flatten()
        val catalogue = remote.await()
        if (owner != LibraryStore.accountUid) return@withContext emptyList()
        model.rank(saved, catalogue, signals, excluded, limit, offline = !online) { song ->
            LibraryStore.allowed(song.id) && (song.localUri.isBlank() || runCatching {
                context.contentResolver.openAssetFileDescriptor(Uri.parse(song.localUri), "r")?.use { true } ?: false
            }.getOrDefault(false))
        }
    }
}
