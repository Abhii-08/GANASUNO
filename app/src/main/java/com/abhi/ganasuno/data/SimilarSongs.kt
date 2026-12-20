package com.abhi.ganasuno.data

/** Song-level matching shared by the player and the endless queue. No Android or network dependencies. */
internal class SimilarSongs(private val seed: Song, source: String? = null) {
    data class Signals(
        val relatedArtists: List<String> = emptyList(),
        val samePlaylist: Set<String> = emptySet(),
        val favourites: Set<String> = emptySet(),
        val chosenArtists: List<String> = emptyList(),
        val recent: Set<String> = emptySet(),
        val skips: Map<String, Int> = emptyMap(),
        val language: String = "",
        val albums: Map<String, String> = emptyMap(),
    )

    private val languages = setOf("hindi", "punjabi", "english", "tamil", "telugu", "bengali", "marathi")
    private val credits = Regex("""\s*(?:,|&|;|\b(?:feat|ft)\b\.?)\s*""", RegexOption.IGNORE_CASE)
    private fun artists(song: Song) = song.artist.split(credits).map(MusicRanking::key)
        .filterNot { it.isBlank() || it == "unknown artist" || it == "various artists" }.toSet()

    private fun canonical(raw: Set<String>): Set<String> = raw.mapTo(linkedSetOf()) {
        when (it) {
            "bollywood" -> "hindi"
            "love" -> "romantic"
            else -> it
        }
    }

    // A named search or playlist can supply missing context. Never forward its raw name.
    private val seedTags = canonical(MusicRanking.context(seed))
    private val hints = canonical(MusicRanking.tags(source.orEmpty())).filterNot {
        it in languages && seedTags.any(languages::contains)
    }
    private val tags: Set<String> = seedTags + hints
    private val seedLanguages = tags.intersect(languages)
    private val seedArtists = artists(seed)
    private val seedTitle = Batch17.versionKey(seed.title)

    /** At most two cached music searches. User-edited album names stay on the device. */
    fun queries(hasAlbumOverride: Boolean = false): List<String> {
        if (seed.live || seed.localUri.isNotBlank() || !Batch16.valid("video", seed.id)) return emptyList()
        val artist = seed.artist.trim().take(120).takeIf { seedArtists.isNotEmpty() }
        val album = seed.album.trim().take(120)
        return buildList {
            if (tags.isNotEmpty()) {
                val query = tags.joinToString(" ") + " songs"
                add(query)
                if (artist != null) add("$artist $query")
            } else {
                if (artist != null) add("$artist songs mix")
                if (!hasAlbumOverride && album.isNotEmpty() && !Batch17.isVersion(seed.title, album)) add("$album songs")
            }
        }.distinct()
    }

    private data class Match(val song: Song, val artist: String, val title: List<String>, val score: Int)

    fun rank(
        saved: List<Song>,
        remote: List<Song> = emptyList(),
        signals: Signals = Signals(),
        excluded: Set<String> = emptySet(),
        limit: Int = 15,
        offline: Boolean = false,
        allowed: (Song) -> Boolean = { true },
    ): List<Song> {
        if (seed.live || limit <= 0) return emptyList()
        val localOnly = offline || seed.localUri.isNotBlank()
        val album = MusicRanking.key(signals.albums[seed.id] ?: seed.album)
        val related = signals.relatedArtists.map(MusicRanking::key).toSet()
        val chosen = signals.chosenArtists.map(MusicRanking::key).toSet()
        val preferred = MusicRanking.language(signals.language)
        val contextualHits = if (tags.isNotEmpty() && !localOnly) remote.mapTo(hashSetOf()) { it.id } else emptySet()

        val ranked = (saved.asSequence() + remote.asSequence())
            .filter { !it.live && it.id != seed.id && it.id !in excluded && it.title.isNotBlank() }
            .filter { if (localOnly) Batch18.local(it) else it.localUri.isBlank() && Batch16.valid("video", it.id) }
            .distinctBy { it.id }
            .mapNotNull { song ->
                val skips = signals.skips[song.id] ?: 0
                if (skips >= 3) return@mapNotNull null
                val title = Batch17.versionKey(song.title)
                if (title.isEmpty() || title == seedTitle) return@mapNotNull null
                val candidate = signals.albums[song.id]?.let { song.copy(album = it) } ?: song
                val songTags = canonical(MusicRanking.context(candidate))
                val language = songTags.intersect(languages)
                if (seedLanguages.isNotEmpty() && language.isNotEmpty() && language.none(seedLanguages::contains)) {
                    return@mapNotNull null
                }

                val names = artists(song)
                var score = when {
                    names.any(seedArtists::contains) -> 40
                    names.any(related::contains) || MusicRanking.key(song.artist) in related -> 24
                    else -> 0
                }
                if (album.isNotBlank() && album == MusicRanking.key(candidate.album)) score += 46
                if (song.id in signals.samePlaylist) score += 25
                score += 22 * tags.count(songTags::contains)
                // Many catalogue rows have no language or genre label, even for a targeted search.
                if (song.id in contextualHits) score += 10
                if (score == 0) return@mapNotNull null

                // Personal taste breaks ties. It cannot qualify an unrelated track on its own.
                if (song.id in signals.favourites) score += 6
                if (names.any(chosen::contains)) score += 5
                if (preferred in songTags) score += 4
                if (song.id in signals.recent) score -= 16
                score -= skips * 22
                Match(song, names.firstOrNull().orEmpty(), title, score)
            }
            .sortedByDescending { it.score }
            .distinctBy { it.title to it.artist }
            .toMutableList()

        // Interleave artists of comparable relevance, without starving a small library.
        val result = mutableListOf<Song>()
        var previous = ""
        while (ranked.isNotEmpty() && result.size < limit) {
            val next = ranked.indexOfFirst { it.artist != previous && it.score >= ranked.first().score - 24 }
            val match = ranked.removeAt(if (previous.isNotEmpty() && next >= 0) next else 0)
            if (!allowed(match.song)) continue
            result.add(match.song)
            previous = match.artist
        }
        return result
    }
}
