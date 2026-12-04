package com.abhi.ganasuno.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal object CloudLibraryCodec {
    data class Value(val kind: String, val body: String, val eventAt: Long = 0) {
        val collection get() = when (kind) {
            "history" -> CloudLibraryPolicy.HISTORY
            "search" -> CloudLibraryPolicy.SEARCH
            else -> CloudLibraryPolicy.LIBRARY
        }
        fun json() = JSONObject(body)
    }

    private val providerId = Regex("[A-Za-z0-9_-]{11}")
    private val stableId = Regex("[a-f0-9]{64}")
    private val covers = object : LinkedHashMap<String, String>(12, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 12
    }
    private val jpeg = Regex("[A-Za-z0-9+/=]+")
    fun obj(parent: JSONObject, key: String) = parent.optJSONObject(key) ?: JSONObject()
    fun rows(parent: JSONObject, key: String) = parent.optJSONArray(key) ?: JSONArray()
    fun keys(parent: JSONObject) = parent.keys().asSequence().toList()
    fun items(rows: JSONArray) = (0 until rows.length()).mapNotNull(rows::optJSONObject)

    fun sameJson(first: JSONObject, second: JSONObject): Boolean {
        if (first.length() != second.length()) return false
        return keys(first).all { key ->
            val left = first.opt(key)
            val right = second.opt(key)
            when {
                left is JSONObject && right is JSONObject -> sameJson(left, right)
                left is Number && right is Number -> left.toDouble() == right.toDouble()
                else -> left == right
            }
        }
    }

    private fun cleanSong(row: JSONObject): JSONObject? {
        val id = row.optString("id")
        if (!providerId.matches(id) || row.optString("uri").isNotEmpty() || row.optBoolean("l")) return null
        return JSONObject().put("id", id).put("t", row.optString("t").take(250))
            .put("a", row.optString("a").take(250)).put("d", row.optString("d").take(32))
            .put("album", row.optString("album").take(250))
            .put("th", row.optString("th").substringBefore('?').substringBefore('#').takeIf {
                it.length <= 900 && (it.startsWith("https://i.ytimg.com/") ||
                    it.startsWith("https://img.youtube.com/") || it.startsWith("https://lh3.googleusercontent.com/"))
            }.orEmpty())
    }

    private fun coverPreview(original: String): String {
        if (original.length > 300_000 || original.isEmpty() || !jpeg.matches(original)) return ""
        if (original.length <= 16_000) return original
        return synchronized(covers) {
            covers.getOrPut(original) {
                runCatching {
                    val bytes = android.util.Base64.decode(original, android.util.Base64.DEFAULT)
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    val scale = 96.0 / maxOf(bitmap.width, bitmap.height)
                    val thumbnail = android.graphics.Bitmap.createScaledBitmap(bitmap,
                        (bitmap.width * scale).toInt().coerceAtLeast(1),
                        (bitmap.height * scale).toInt().coerceAtLeast(1), true)
                    val output = java.io.ByteArrayOutputStream()
                    check(thumbnail.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, output))
                    android.util.Base64.encodeToString(output.toByteArray(), android.util.Base64.NO_WRAP)
                        .takeIf { it.length <= 16_000 }.orEmpty()
                }.getOrDefault("")
            }
        }
    }

    fun library(root: JSONObject, old: Map<String, Value>, legacy: Boolean = false): Map<String, Value> = buildMap {
        fun record(id: String, kind: String, body: JSONObject) { put(id, Value(kind, body.toString())) }
        items(rows(root, "favorites")).mapNotNull(::cleanSong).forEach { song ->
            record(CloudLibraryPolicy.id("youtube:${song.getString("id")}"), "favorite", song)
        }
        val albums = obj(root, "favorite_albums_v18")
        keys(albums).forEach { key ->
            val album = albums.optJSONObject(key) ?: return@forEach
            val title = album.optString("title").take(200)
            val artist = album.optString("artist").take(300)
            if (title.isNotBlank()) record(CloudLibraryPolicy.id("album:${Batch18.albumKey(title, artist)}"),
                "album", JSONObject().put("title", title).put("artist", artist))
        }
        val followed = rows(root, "followed")
        for (index in 0 until followed.length()) {
            val name = followed.optString(index).trim().take(200)
            if (name.isNotEmpty()) record(CloudLibraryPolicy.id("artist:${CloudLibraryPolicy.textKey(name)}"),
                "artist", JSONObject().put("name", name))
        }
        val lists = obj(root, "playlists")
        val ids = obj(root, "cloud_playlist_ids")
        val covers = obj(root, "covers_v10")
        val aliases = obj(root, "cloud_name_aliases")
        val localOnly = obj(root, "cloud_local_playlists")
        val descriptions = obj(root, "playlist_descriptions")
        val oldTracks = old.entries.filter { it.value.kind == "entry" }.groupBy { it.value.json().optString("playlist") }
        keys(lists).forEach { name ->
            val playlistId = ids.optString(name).takeIf(stableId::matches)
                ?: CloudLibraryPolicy.id(if (legacy) "legacy:${CloudLibraryPolicy.textKey(name)}" else UUID.randomUUID().toString())
            ids.put(name, playlistId)
            val tracks = items(rows(lists, name)).mapNotNull(::cleanSong)
            if (localOnly.optBoolean(playlistId) && tracks.isEmpty()) return@forEach
            val cover = coverPreview(covers.optString(name))
            val metadata = JSONObject().put("name", aliases.optString(name, name).take(100))
                .put("description", descriptions.optString(name).take(1000)).put("cover", cover)
            record(playlistId, "playlist", metadata)
            val occurrences = mutableMapOf<String, Int>()
            val entries = tracks.associateBy { song ->
                val songId = song.getString("id")
                val occurrence = occurrences.getOrDefault(songId, 0)
                occurrences[songId] = occurrence + 1
                CloudLibraryPolicy.id("entry:$playlistId:$songId:$occurrence")
            }
            val previous = oldTracks[playlistId].orEmpty().map { it.key to it.value.json().optDouble("rank") }
                .filter { it.second.isFinite() }.sortedWith(compareBy({ it.second }, { it.first }))
            val ranks = CloudLibraryPolicy.ranks(previous, entries.keys.toList())
            entries.forEach { (id, song) ->
                record(id, "entry", JSONObject().put("playlist", playlistId).put("rank", ranks.getValue(id)).put("song", song))
            }
        }
        root.put("cloud_playlist_ids", ids)
        val options = obj(root, "cloud_account_options")
        keys(options).forEach { key ->
            val value = options.optInt(key, Int.MIN_VALUE)
            if (CloudLibraryPolicy.options[key]?.contains(value) == true)
                record(CloudLibraryPolicy.id("option:$key"), "option", JSONObject().put("key", key).put("value", value))
        }
        options.optString("audio_lang").takeIf { options.has("audio_lang") && it.matches(Regex("[A-Za-z-]{0,20}")) }
            ?.let { record(CloudLibraryPolicy.id("option:audio_lang"), "language", JSONObject().put("value", it)) }
    }

    fun historyId(row: JSONObject, device: String): String? {
        val song = row.optString("id")
        val at = row.optLong("at")
        if (!providerId.matches(song) || row.optString("uri").isNotEmpty() || at <= 0) return null
        val bucket = at / CloudLibraryPolicy.HISTORY_BUCKET * CloudLibraryPolicy.HISTORY_BUCKET
        return CloudLibraryPolicy.id("listen:$device:$bucket:$song")
    }

    fun history(root: JSONObject, device: String, now: Long): Map<String, Value> {
        val groups = linkedMapOf<String, JSONObject>()
        items(rows(root, "history")).takeLast(3000).forEach { row ->
            // Imported cloud rows remain playable locally but never become new uploads.
            if (row.has("cloudId")) return@forEach
            val song = cleanSong(row) ?: return@forEach
            val at = row.optLong("at")
            if (at !in (now - CloudLibraryPolicy.HISTORY_WINDOW)..now) return@forEach
            val id = historyId(row, device) ?: return@forEach
            val group = groups.getOrPut(id) { song.put("at", at).put("ms", 0L) }
            group.put("at", maxOf(group.optLong("at"), at))
            group.put("ms", (group.optLong("ms") + row.optLong("ms").coerceIn(0, 600_000)).coerceAtMost(600_000))
        }
        return groups.entries.toList().takeLast(500).associate { (id, value) ->
            id to Value("history", value.toString(), value.optLong("at"))
        }
    }

    fun searches(root: JSONObject): Map<String, Value> = buildMap {
        val rows = rows(root, "searches")
        val times = obj(root, "cloud_search_times")
        for (i in 0 until minOf(rows.length(), 50)) {
            val query = rows.optString(i).trim().take(120)
            val at = times.optLong(CloudLibraryPolicy.textKey(query))
            if (query.isNotEmpty() && at > 0) put(CloudLibraryPolicy.id("search:${CloudLibraryPolicy.textKey(query)}"),
                Value("search", JSONObject().put("query", query).put("at", at).toString(), at))
        }
    }

    fun validate(value: Value): Boolean = runCatching {
        val row = value.json()
        when (value.kind) {
            "favorite" -> cleanSong(row)?.let { sameJson(it, row) } == true
            "album" -> row.getString("title").length in 1..200 && row.getString("artist").length <= 300
            "artist" -> row.getString("name").length in 1..200
            "playlist" -> row.getString("name").length in 1..100 && row.getString("description").length <= 1000 &&
                row.getString("cover").let { it.isEmpty() || it.length <= 16_000 && jpeg.matches(it) }
            "entry" -> stableId.matches(row.getString("playlist")) && row.getDouble("rank").isFinite() &&
                row.getJSONObject("song").let { cleanSong(it)?.let { clean -> sameJson(clean, it) } == true }
            "history" -> value.eventAt == row.getLong("at") && value.eventAt > 0 &&
                row.getLong("ms") in 1..600_000 && cleanSong(row) != null
            "search" -> value.eventAt == row.getLong("at") && value.eventAt > 0 && row.getString("query").length in 1..120
            "option" -> CloudLibraryPolicy.options[row.getString("key")]?.contains(row.getInt("value")) == true
            "language" -> row.getString("value").matches(Regex("[A-Za-z-]{0,20}"))
            else -> false
        }
    }.getOrDefault(false)

    fun materializeLibrary(root: JSONObject, records: Map<String, Value>) {
        val favorites = items(rows(root, "favorites")).filter { it.optString("uri").isNotBlank() }
        val lists = obj(root, "playlists")
        val existingIds = obj(root, "cloud_playlist_ids")
        val oldNames = keys(existingIds).associateBy { existingIds.optString(it) }
        val out = JSONObject()
        val aliases = JSONObject()
        val ids = JSONObject()
        val covers = JSONObject()
        val descriptions = JSONObject()
        val options = JSONObject()
        val tracks = records.entries.filter { it.value.kind == "entry" }.groupBy { it.value.json().getString("playlist") }
        records.toSortedMap().forEach { (id, value) ->
            if (value.kind != "playlist") return@forEach
            val row = value.json()
            val name = row.getString("name")
            var localName = name
            var suffix = 2
            while (out.has(localName)) localName = "${name.take(90)} (${suffix++})"
            val local = oldNames[id]?.let { previous -> items(rows(lists, previous)) }.orEmpty()
                .filter { it.optString("uri").isNotBlank() }
            val remote = tracks[id].orEmpty().sortedWith(compareBy({ it.value.json().getDouble("rank") }, { it.key }))
                .map { it.value.json().getJSONObject("song") }.toMutableList()
            // Preserve local-only tracks at their previous positions when possible.
            local.forEach { song ->
                val index = oldNames[id]?.let { previous ->
                    items(rows(lists, previous)).indexOfFirst { it.optString("id") == song.optString("id") }
                } ?: remote.size
                remote.add(index.coerceIn(0, remote.size), song)
            }
            ids.put(localName, id)
            out.put(localName, JSONArray(remote))
            if (localName != name) aliases.put(localName, name)
            val localArt = oldNames[id]?.let { obj(root, "covers_v10").optString(it) }.orEmpty()
            val cloudArt = row.getString("cover")
            covers.put(localName, if (localArt.isNotEmpty() && coverPreview(localArt) == cloudArt) localArt else cloudArt)
            descriptions.put(localName, row.getString("description"))
        }
        // Keep local-only tracks accessible when a remote playlist is deleted.
        keys(lists).filter { former -> !idsContains(ids, existingIds.optString(former)) }.forEach { former ->
            val local = items(rows(lists, former)).filter { it.optString("uri").isNotBlank() }
            if (local.isNotEmpty()) {
                val name = if (!out.has(former)) former else "${former.take(88)} (local only)"
                val oldId = existingIds.optString(former)
                val localId = oldId.takeIf { obj(root, "cloud_local_playlists").optBoolean(it) }
                    ?: CloudLibraryPolicy.id("local-only:$oldId:$former")
                ids.put(name, localId)
                out.put(name, JSONArray(local))
                obj(root, "cloud_local_playlists").also { it.put(localId, true); root.put("cloud_local_playlists", it) }
                covers.put(name, obj(root, "covers_v10").optString(former))
                descriptions.put(name, obj(root, "playlist_descriptions").optString(former))
            }
        }
        val savedAlbums = JSONObject()
        val followed = JSONArray()
        val online = JSONArray()
        records.toSortedMap().forEach { (_, value) ->
            val row = value.json()
            when (value.kind) {
                "favorite" -> online.put(row)
                "album" -> savedAlbums.put(Batch18.albumKey(row.getString("title"), row.getString("artist")), row)
                "artist" -> followed.put(row.getString("name"))
                "option" -> options.put(row.getString("key"), row.getInt("value"))
                "language" -> options.put("audio_lang", row.getString("value"))
            }
        }
        favorites.forEach { online.put(it) }
        root.put("favorites", online).put("playlists", out).put("cloud_playlist_ids", ids)
            .put("covers_v10", covers).put("playlist_descriptions", descriptions).put("cloud_name_aliases", aliases)
            .put("favorite_albums_v18", savedAlbums).put("followed", followed).put("cloud_account_options", options)
    }

    private fun idsContains(ids: JSONObject, id: String) = keys(ids).any { ids.optString(it) == id }
}
