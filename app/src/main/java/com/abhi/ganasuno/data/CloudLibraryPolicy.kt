package com.abhi.ganasuno.data

import java.security.MessageDigest
import java.util.Locale

internal object CloudLibraryPolicy {
    const val PAGE = 100L
    const val BATCH = 20
    const val HISTORY_WINDOW = 30L * 24 * 60 * 60 * 1000
    const val HISTORY_BUCKET = 5L * 60 * 1000
    const val LIBRARY = "libraryRecords"
    const val HISTORY = "listeningRecords"
    const val SEARCH = "searchRecords"

    enum class Bucket(val path: String, val settingsDocument: String? = null) {
        PLAYLISTS("playlists"),
        FAVORITES("favorites"),
        HISTORY("history"),
        OPTIONS("settings/accountPreferences/items", "accountPreferences"),
        SEARCH("settings/searchHistory/items", "searchHistory"),
    }

    fun bucket(kind: String): Bucket = when (kind) {
        "playlist", "entry" -> Bucket.PLAYLISTS
        "favorite", "album", "artist" -> Bucket.FAVORITES
        "option", "language" -> Bucket.OPTIONS
        "history" -> Bucket.HISTORY
        "search" -> Bucket.SEARCH
        else -> error("Unsupported library record")
    }

    private val sha256 = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
    private val hex = "0123456789abcdef"

    fun id(value: String): String {
        val digest = requireNotNull(sha256.get()).digest(value.toByteArray(Charsets.UTF_8))
        return buildString(64) {
            digest.forEach { byte ->
                val n = byte.toInt() and 0xff
                append(hex[n ushr 4])
                append(hex[n and 15])
            }
        }
    }

    fun textKey(value: String) = value.trim().lowercase(Locale.ROOT)

    fun shouldApply(base: Long, actual: Long, deleting: Boolean, deleted: Boolean, migration: Boolean): Boolean =
        if (migration) actual == 0L && !deleting
        else base == actual || (deleting && !deleted && actual > 0)

    val options = mapOf(
        "skip_explicit" to 0..1, "home_limit" to 10..100, "home_source" to 0..1,
    )

    /** Keep existing ranks across insertions and nearby moves, leaving room for concurrent inserts. */
    fun ranks(previous: List<Pair<String, Double>>, next: List<String>): Map<String, Double> {
        val old = previous.toMap()
        if (previous.map { it.first } == next) return old
        val tails = ArrayList<Int>()
        val parents = IntArray(next.size) { -1 }
        next.forEachIndexed { index, key ->
            val rank = old[key] ?: return@forEachIndexed
            var lo = 0
            var hi = tails.size
            while (lo < hi) {
                val middle = (lo + hi) / 2
                if (old.getValue(next[tails[middle]]) < rank) lo = middle + 1 else hi = middle
            }
            if (lo > 0) parents[index] = tails[lo - 1]
            if (lo == tails.size) tails += index else tails[lo] = index
        }
        val anchors = generateSequence(tails.lastOrNull()) { index -> parents[index].takeIf { it >= 0 } }
            .toList().asReversed()
        val result = linkedMapOf<String, Double>()
        var start = 0
        var lower = anchors.firstOrNull()?.let { old.getValue(next[it]) - (it + 1) * 1024.0 } ?: 0.0
        for (anchor in anchors + next.size) {
            val upper = if (anchor < next.size) old.getValue(next[anchor]) else lower + (anchor - start + 1) * 1024
            val step = (upper - lower) / (anchor - start + 1)
            if (step <= 0.000001 && anchor > start) return next.withIndex().associate { it.value to it.index * 1024.0 }
            for (i in start until anchor) result[next[i]] = lower + step * (i - start + 1)
            if (anchor < next.size) result[next[anchor]] = upper
            start = anchor + 1
            lower = upper
        }
        return result
    }
}
