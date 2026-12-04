package com.abhi.ganasuno.data

import java.util.Locale

internal object MusicRanking {
    private val words = Regex("[\\p{L}\\p{M}\\p{N}]+")
    private val contextTerms = setOf(
        "hindi", "punjabi", "bollywood", "english", "tamil", "telugu", "bengali", "marathi",
        "sad", "romantic", "love", "lofi", "acoustic", "indie", "pop", "rock", "jazz",
        "classical", "folk", "rap", "hip hop", "dance", "sufi", "bhajan", "devotional",
    )

    private fun key(value: String) = words.findAll(value.lowercase(Locale.ROOT)).joinToString(" ") { it.value }
    private fun includes(text: String, term: String) = " $text ".contains(" $term ")
    private fun tags(value: String): Set<String> {
        val text = key(value).replace("lo fi", "lofi").replace("hiphop", "hip hop")
        return contextTerms.filterTo(linkedSetOf()) { includes(text, it) }
    }
    fun context(song: Song) = tags("${song.title} ${song.album}")
    fun language(code: String) = when (code.substringBefore('-').lowercase(Locale.ROOT)) {
        "hi" -> "hindi"
        "pa" -> "punjabi"
        "en" -> "english"
        "ta" -> "tamil"
        "te" -> "telugu"
        "bn" -> "bengali"
        "mr" -> "marathi"
        else -> ""
    }

    fun artistMatch(song: Song, name: String): Boolean {
        val artist = key(name)
        return artist.isNotBlank() && includes(key(song.artist), artist)
    }

    fun similarContext(seed: Song, candidate: Song) = context(seed).intersect(context(candidate)).size

    fun autoplayQuery(seed: Song): String {
        val context = context(seed)
        return if (context.isNotEmpty()) (context + "songs").joinToString(" ")
        else seed.artist.trim().takeIf(String::isNotBlank)?.let { "$it songs mix" }.orEmpty()
    }

    fun rank(
        candidates: List<Song>,
        artists: List<String>,
        recent: List<Song>,
        favourites: List<Song>,
        searches: List<String>,
        language: String,
        skips: Map<String, Int>,
        related: List<String>,
    ): List<Song> {
        val favIds = favourites.mapTo(hashSetOf()) { it.id }
        val recentIds = recent.take(10).mapTo(hashSetOf()) { it.id }
        val familiarArtists = (recent.take(25) + favourites.take(25)).map { it.artist }
            .filter(String::isNotBlank).groupingBy(::key).eachCount()
        val likedTags = (recent.take(12).flatMap(::context) + favourites.take(12).flatMap(::context) +
            searches.take(8).flatMap(::tags)).groupingBy { it }.eachCount()
        val recentSearch = searches.take(8).map(::key).filter { it.length >= 3 }
        val preferredLanguage = language(language)
        return candidates.filterNot { it.live }.distinctBy { it.id }.sortedByDescending { song ->
            val songTags = context(song)
            val text = key("${song.title} ${song.artist} ${song.album}")
            (if (artists.any { artistMatch(song, it) }) 45 else 0) +
                (if (related.any { artistMatch(song, it) }) 12 else 0) +
                (familiarArtists[key(song.artist)] ?: 0).coerceAtMost(6) * 3 +
                (if (song.id in favIds) 12 else 0) -
                (if (song.id in recentIds) 22 else 0) +
                (if (preferredLanguage in songTags) 10 else 0) +
                songTags.sumOf { likedTags[it]?.coerceAtMost(5) ?: 0 } * 2 +
                recentSearch.count { includes(text, it) } * 4 -
                (skips[song.id] ?: 0).coerceAtMost(5) * 19
        }.distinctBy { key(it.title) to key(it.artist) }
    }
}
