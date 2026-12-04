import com.abhi.ganasuno.data.CloudLibraryCodec
import com.abhi.ganasuno.data.CloudLibraryJournal
import com.abhi.ganasuno.data.CloudLibraryPolicy
import org.json.JSONArray
import org.json.JSONObject

fun main() {
    var checks = 0
    fun verify(condition: Boolean) { check(condition); checks++ }
    val policy = CloudLibraryPolicy
    val playlist = "First playlist"
    val song = JSONObject().put("id", "abcdefghijk").put("t", "Song").put("a", "Artist")
        .put("uri", "").put("th", "https://i.ytimg.com/vi/abcdefghijk/default.jpg")
    val local = song.toString().let(::JSONObject).put("id", "local:content://test/1").put("uri", "content://test/1")
    val root = JSONObject().put("playlists", JSONObject().put(playlist, JSONArray(listOf(song, song, local))))
        .put("favorites", JSONArray(listOf(song, local)))
    val before = CloudLibraryCodec.library(root, emptyMap())
    val id = before.entries.single { it.value.kind == "playlist" }.key
    val favorite = before.entries.single { it.value.kind == "favorite" }
    verify(before.values.count { it.kind == "entry" } == 2)
    verify(before.values.none { it.body.contains("content://") })
    verify(before.values.all(CloudLibraryCodec::validate))
    verify(before.keys.all { it.matches(Regex("[a-f0-9]{64}")) })

    val state = CloudLibraryJournal(JSONObject())
    state.reconcile(policy.LIBRARY, before, removeMissing = true)
    val initial = state.operations(0)
    verify(initial.size == before.size)
    val recovered = CloudLibraryJournal(JSONObject(state.json.toString()))
    verify(recovered.operations(0) == initial)
    verify(!recovered.history && !recovered.search)
    verify(recovered.collections() == listOf(policy.LIBRARY))

    val first = initial.first { it.id == id }
    val edited = first.value.copy(body = first.value.json().put("description", "Updated").toString())
    recovered.reconcile(policy.LIBRARY, before + (id to edited), removeMissing = true)
    recovered.acknowledge(first, CloudLibraryJournal.Server(id, first.value, 1, false, first.token))
    val second = recovered.operations(0).first { it.id == id }
    verify(second.base == 1L && second.value == edited)
    recovered.acknowledge(second, CloudLibraryJournal.Server(id, edited, 2, false, second.token))
    verify(recovered.operations(0).none { it.id == id })
    recovered.receive(CloudLibraryJournal.Server(id, first.value, 1, false, first.token))
    verify(recovered.desired(policy.LIBRARY).getValue(id) == edited)

    val other = CloudLibraryJournal(JSONObject())
    val deleted = favorite.value.copy(body = "{}")
    other.receive(CloudLibraryJournal.Server(favorite.key, deleted, 4, true, "remote-deletion"))
    other.migrate(before)
    verify(other.operations(0).none { it.id == favorite.key })
    verify(!policy.shouldApply(0, 4, false, true, true))
    verify(!policy.shouldApply(3, 4, false, true, false))
    verify(policy.shouldApply(4, 4, false, true, false))
    verify(policy.shouldApply(3, 4, true, false, false))
    verify(!policy.shouldApply(3, 4, false, false, false))
    verify(policy.shouldApply(0, 0, false, false, true))

    val clean = JSONObject()
    CloudLibraryCodec.materializeLibrary(clean, before)
    verify(CloudLibraryCodec.rows(CloudLibraryCodec.obj(clean, "playlists"), playlist).length() == 2)
    verify(CloudLibraryCodec.library(clean, before) == before)
    verify(CloudLibraryCodec.rows(clean, "favorites").length() == 1)
    CloudLibraryCodec.materializeLibrary(root, before - id)
    verify(CloudLibraryCodec.rows(CloudLibraryCodec.obj(root, "playlists"), playlist).length() == 1)
    verify(CloudLibraryCodec.library(root, before - id).values.none { it.kind == "playlist" })

    val old = listOf("a" to 100.0, "b" to 200.0, "c" to 300.0, "d" to 400.0)
    val inserted = policy.ranks(old, listOf("a", "b", "x", "c", "d"))
    verify(old.all { (key, rank) -> inserted[key] == rank })
    verify(inserted.getValue("x") in 200.0..300.0)
    val reordered = policy.ranks(old, listOf("d", "a", "b", "c"))
    verify(reordered.entries.sortedBy { it.value }.map { it.key } == listOf("d", "a", "b", "c"))
    verify(old.count { (key, rank) -> reordered[key] == rank } == 3)

    val now = policy.HISTORY_BUCKET * 10_000 + 25_000
    val historyRoot = JSONObject().put("history", JSONArray(listOf(
        JSONObject(song.toString()).put("at", now - 10_000).put("ms", 7000),
        JSONObject(song.toString()).put("at", now).put("ms", 8000),
        JSONObject(song.toString()).put("at", now).put("ms", 8000).put("cloudId", "already restored"),
    )))
    val history = CloudLibraryCodec.history(historyRoot, "device-a", now)
    verify(history.size == 1 && history.values.single().json().getLong("ms") == 15_000L)
    verify(history.keys != CloudLibraryCodec.history(historyRoot, "device-b", now).keys)
    val localOnly = CloudLibraryJournal(JSONObject())
    localOnly.history = true
    localOnly.reconcile(policy.HISTORY, history, removeMissing = false)
    verify(localOnly.operations(now).isEmpty())
    verify(localOnly.operations(now + policy.HISTORY_BUCKET).size == 1)
    localOnly.pruneHistory(now + policy.HISTORY_WINDOW + 1)
    verify(localOnly.operations(now + policy.HISTORY_WINDOW + 1).isEmpty())
    verify(CloudLibraryJournal(JSONObject()).desired(policy.LIBRARY).isEmpty())
    verify(policy.bucket("playlist").path == "playlists")
    verify(policy.bucket("entry").path == "playlists")
    verify(listOf("favorite", "album", "artist").all { policy.bucket(it).path == "favorites" })
    verify(policy.bucket("history").path == "history")
    verify(policy.bucket("option").path == "settings/accountPreferences/items")
    verify(policy.bucket("search").path == "settings/searchHistory/items")
    val freshInstall = CloudLibraryJournal(JSONObject())
    freshInstall.receive(CloudLibraryJournal.Server(favorite.key, favorite.value, 1, false, "remote"))
    val restoredRoot = JSONObject()
    CloudLibraryCodec.materializeLibrary(restoredRoot, freshInstall.desired(policy.LIBRARY))
    verify(CloudLibraryCodec.rows(restoredRoot, "favorites").length() == 1)
    verify(freshInstall.operations(0).isEmpty())

    // A device that went offline after syncing a playlist should upload only the new entry.
    val offline = CloudLibraryJournal(JSONObject())
    before.forEach { (key, value) ->
        offline.receive(CloudLibraryJournal.Server(key, value, 1, false, "first-sync"))
    }
    val changedRoot = JSONObject()
    CloudLibraryCodec.materializeLibrary(changedRoot, offline.desired(policy.LIBRARY))
    val addedSong = JSONObject(song.toString()).put("id", "zyxwvutsrqp").put("t", "Offline addition")
    CloudLibraryCodec.rows(CloudLibraryCodec.obj(changedRoot, "playlists"), playlist).put(addedSong)
    offline.reconcile(policy.LIBRARY, CloudLibraryCodec.library(changedRoot, before), removeMissing = true)
    val reopened = CloudLibraryJournal(JSONObject(offline.json.toString()))
    val pendingEntry = reopened.operations(0).single()
    verify(pendingEntry.value.kind == "entry")
    verify(pendingEntry.value.json().getString("playlist") == id)
    val uploaded = CloudLibraryJournal.Server(pendingEntry.id, pendingEntry.value, 1, false, pendingEntry.token)
    reopened.acknowledge(pendingEntry, uploaded)
    verify(reopened.operations(0).isEmpty())

    val secondDevice = CloudLibraryJournal(JSONObject())
    (before + (uploaded.id to uploaded.value)).forEach { (key, value) ->
        secondDevice.receive(CloudLibraryJournal.Server(key, value, 1, false, "device-restore"))
    }
    val secondLibrary = JSONObject()
    CloudLibraryCodec.materializeLibrary(secondLibrary, secondDevice.desired(policy.LIBRARY))
    verify(CloudLibraryCodec.obj(secondLibrary, "cloud_playlist_ids").getString(playlist) == id)
    val restoredTracks = CloudLibraryCodec.items(CloudLibraryCodec.rows(CloudLibraryCodec.obj(secondLibrary, "playlists"), playlist))
    verify(restoredTracks.last().getString("id") == "zyxwvutsrqp")
    verify(restoredTracks.size == 3 && CloudLibraryCodec.rows(secondLibrary, "favorites").length() == 1)
    println("$checks cloud library assertions passed")
}
