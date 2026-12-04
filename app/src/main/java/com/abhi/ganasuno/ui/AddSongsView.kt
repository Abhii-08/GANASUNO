package com.abhi.ganasuno.ui

import android.content.Context
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.abhi.ganasuno.R
import com.abhi.ganasuno.data.LibraryStore
import com.abhi.ganasuno.data.Song
import com.abhi.ganasuno.data.YtApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class AddSongsView(
    context: Context,
    private val owner: String?,
    private val target: LibraryStore.PlaylistTarget,
    private val suggestions: List<Song>,
    private val scope: CoroutineScope,
    private val play: (Song, String, Boolean) -> Unit,
    private val back: () -> Unit,
) : LinearLayout(context) {
    private data class Track(val song: Song, val added: Boolean, val playing: Boolean)

    private var request: Job? = null
    private var results = emptyList<Song>()
    private var added = emptySet<String>()
    private var playingId: String? = null
    private var closed = false
    private val playlistName = context.playlistText(target.name, 14f)
    private val search = EditText(context).apply {
        hint = "Search songs or artists"
        setSingleLine()
        inputType = InputType.TYPE_CLASS_TEXT
        imeOptions = EditorInfo.IME_ACTION_SEARCH
        minHeight = context.playlistDp(52)
        setPaddingRelative(context.playlistDp(14), 0, context.playlistDp(14), 0)
        background = GlassFeatureStyle.surface(context, 16)
    }
    private val status = context.playlistText("", 14f).apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        setPaddingRelative(0, context.playlistDp(10), 0, context.playlistDp(8))
    }
    private val progress = ProgressBar(context).apply { visibility = View.GONE }
    private val rows = PlaylistRows<Track>({ it.song.id }, preview = true, sameContents = Track::equals) { row, entry ->
        val song = entry.song
        row.bind(song.title, song.artist, song.thumb)
        row.markAdded(entry.added, playlistName.text.toString()) { add(song) }
        row.plus?.contentDescription = if (entry.added) "${song.title} added" else "Add ${song.title}"
        row.play?.apply {
            setImageResource(if (entry.playing) R.drawable.ic_pause else R.drawable.ic_play)
            contentDescription = if (entry.playing) "Pause ${song.title}" else "Play ${song.title}"
            setOnClickListener { preview(song, toggle = true) }
        }
        row.setOnClickListener { preview(song, toggle = false) }
    }

    init {
        orientation = VERTICAL
        isFocusableInTouchMode = true
        setPaddingRelative(context.playlistDp(16), context.playlistDp(8), context.playlistDp(16), 0)
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(context.playlistAction(R.drawable.ic_playlist_back, "Back to playlist").apply {
                setOnClickListener { back() }
            })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                setPaddingRelative(context.playlistDp(12), 0, 0, 0)
                addView(context.playlistText("Add Songs", 27f, true).apply {
                    ViewCompat.setAccessibilityHeading(this, true)
                })
                addView(playlistName)
            }, LayoutParams(0, -2, 1f))
        })
        addView(search, LayoutParams(-1, -2).apply { topMargin = context.playlistDp(12) })
        addView(status)
        val spinner = context.playlistDp(28)
        addView(progress, LayoutParams(spinner, spinner).apply { gravity = Gravity.CENTER_HORIZONTAL })
        addView(RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = rows
            itemAnimator = null
        }, LayoutParams(-1, 0, 1f))
        search.doAfterTextChanged { load() }
        search.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_SEARCH) false else {
                load(immediate = true)
                true
            }
        }
        refreshLibrary()
        load(immediate = true)
    }

    fun refreshLibrary() {
        val name = LibraryStore.playlistName(owner, target)
        if (name != null) playlistName.text = name
        added = name?.let { LibraryStore.playlist(it).mapTo(hashSetOf()) { song -> song.id } }.orEmpty()
        renderRows()
    }

    fun playback(id: String?) {
        if (playingId == id) return
        playingId = id
        renderRows()
    }

    fun close() {
        closed = true
        request?.cancel()
    }

    private fun preview(song: Song, toggle: Boolean) {
        val name = LibraryStore.playlistName(owner, target) ?: return report("Playlist is unavailable")
        play(song, name, toggle)
    }

    private fun add(song: Song) {
        val saved = runCatching { LibraryStore.addToPlaylist(owner, target, listOf(song)) }
        refreshLibrary()
        report(when {
            saved.getOrDefault(false) -> "Added to playlist on this device"
            saved.isFailure -> "Could not save song. Try again."
            song.id in added -> "Song is already in this playlist"
            else -> "Playlist is unavailable"
        })
    }

    private fun report(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private fun renderRows() {
        rows.submitList(results.map { Track(it, it.id in added, it.id == playingId) })
    }

    private fun load(immediate: Boolean = false) {
        request?.cancel()
        val query = search.text.toString().trim()
        val terms = query.split(Regex("\\s+"))
        val local = suggestions.filter { song ->
            val searchable = "${song.title} ${song.artist}"
            terms.all { searchable.contains(it, ignoreCase = true) }
        }.distinctBy { it.id }.take(50)
        results = local
        renderRows()
        if (query.isEmpty() && local.isNotEmpty()) {
            status.text = "Suggested songs"
            progress.visibility = View.GONE
            return
        }
        status.text = if (query.isEmpty()) "Loading suggestions…" else "Searching…"
        progress.visibility = View.VISIBLE
        request = scope.launch {
            if (!immediate) delay(330)
            try {
                val remote = YtApi.searchSongsAsync(query.ifEmpty { "popular songs" }, 40)
                if (closed || owner != LibraryStore.accountUid) return@launch
                results = (local + remote).distinctBy { it.id }
                status.text = when {
                    results.isEmpty() -> "No songs found"
                    query.isEmpty() -> "Suggested songs"
                    else -> "Search results"
                }
                renderRows()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (!closed) status.text = if (local.isEmpty()) {
                    "Online search unavailable. Press Search to retry."
                } else "Online search unavailable. Showing saved songs."
            }
            progress.visibility = View.GONE
        }
    }
}
