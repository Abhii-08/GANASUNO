package com.abhi.ganasuno.ui

import android.content.Context
import android.text.InputFilter
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.abhi.ganasuno.data.LibraryStore
import com.abhi.ganasuno.data.Song
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

internal class PlaylistSelectionSheet(
    private val context: Context,
    private val selected: List<Song>,
    private val onSaved: () -> Unit,
) {
    private val owner = LibraryStore.accountUid
    private val selectedIds = selected.mapTo(hashSetOf()) { it.id }
    private val dialog = BottomSheetDialog(context)
    private val feedback = context.playlistText("", 13f).apply {
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val empty = context.playlistText("No playlists yet", 15f).apply {
        gravity = Gravity.CENTER
    }
    private val rows = PlaylistRows<LibraryStore.PlaylistSummary>(
        { it.target.id ?: it.target.name }, sameContents = LibraryStore.PlaylistSummary::equals
    ) { row, list ->
        val name = list.target.name
        val count = if (list.count == 1) "1 song" else "${list.count} songs"
        row.bind(name, count, list.thumbnail, list.cover)
        row.markAdded(list.containsSelection, name) { add(list.target) }
    }
    private val list = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context)
        adapter = rows
        itemAnimator = null
    }
    private val field = EditText(context).apply {
        hint = "Playlist name"
        setSingleLine()
        filters = arrayOf(InputFilter.LengthFilter(100))
        imeOptions = EditorInfo.IME_ACTION_DONE
    }
    private val editor = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    private val createButton = button("Create New Playlist") {
        editor.visibility = View.VISIBLE
        field.requestFocus()
        field.post {
            if (dialog.isShowing && field.hasFocus()) keyboard.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }
    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    fun show(onDismiss: () -> Unit) {
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            background = GlassFeatureStyle.dialog(context)
            val spacing = context.playlistDp(16)
            setPaddingRelative(spacing, spacing, spacing, spacing)
            addView(context.playlistText("Add to Playlist", 25f, true).apply {
                ViewCompat.setAccessibilityHeading(this, true)
            })
            val first = selected.first()
            val preview = PlaylistRow(context, add = false).apply {
                if (selected.size == 1) bind(first.title, first.artist, first.thumb)
                else bind("${selected.size} songs", first.title, first.thumb)
            }
            addView(preview, LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.playlistDp(8) })
            addView(createButton, LinearLayout.LayoutParams(-1, -2))
            editor.addView(field, LinearLayout.LayoutParams(-1, -2))
            editor.addView(button("Create and Add") { create() }, LinearLayout.LayoutParams(-1, -2))
            addView(editor)
            addView(feedback)
            addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(button("Done") { dismiss() }, LinearLayout.LayoutParams(-1, -2))
        }
        field.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) false else {
                create()
                true
            }
        }
        dialog.setContentView(panel, android.view.ViewGroup.LayoutParams(
            -1, context.playlistDp((context.resources.configuration.screenHeightDp * .85f).toInt())
        ))
        dialog.setOnDismissListener { onDismiss() }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        refresh()
    }

    fun dismiss() = dialog.dismiss()

    fun refresh() {
        if (owner != LibraryStore.accountUid) {
            dismiss()
            return
        }
        val playlists = LibraryStore.playlistSummaries(owner, selectedIds)
        empty.visibility = if (playlists.isEmpty()) View.VISIBLE else View.GONE
        list.visibility = if (playlists.isEmpty()) View.GONE else View.VISIBLE
        rows.submitList(playlists)
    }

    private fun add(target: LibraryStore.PlaylistTarget) {
        val result = runCatching { LibraryStore.addToPlaylist(owner, target, selected) }
        val name = LibraryStore.playlistName(owner, target)
        when {
            result.getOrDefault(false) -> saved("Added to ${name ?: target.name} on this device")
            result.isFailure -> message("Could not save songs. Try again.")
            name == null -> message("Playlist is unavailable")
            else -> message("Selection is already in $name")
        }
        refresh()
    }

    private fun create() {
        val name = field.text.toString().trim()
        if (name.isEmpty()) {
            field.error = "Enter a playlist name"
            return
        }
        val result = runCatching { LibraryStore.createWithSongs(owner, name, selected) }
        if (!result.getOrDefault(false)) {
            field.error = if (result.isFailure) "Could not save playlist. Try again."
            else "That playlist name is already in use"
            return
        }
        keyboard.hideSoftInputFromWindow(field.windowToken, 0)
        field.clearFocus()
        field.text.clear()
        editor.visibility = View.GONE
        saved("Created $name and added your selection on this device")
        refresh()
    }

    private fun saved(text: String) {
        onSaved()
        message(text)
        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
    }

    private fun message(text: String) {
        feedback.text = text
        feedback.visibility = View.VISIBLE
    }

    private fun button(label: String, click: () -> Unit) = Button(context).apply {
        text = label
        isAllCaps = false
        minHeight = context.playlistDp(48)
        backgroundTintList = null
        background = GlassFeatureStyle.surface(context, 16)
        foreground = GlassFeatureStyle.ripple(context, 16)
        setTextColor(GlassFeatureStyle.primary(context))
        setOnClickListener { click() }
    }
}
