package com.abhi.ganasuno.ui

import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.abhi.ganasuno.R
import com.abhi.ganasuno.data.LibraryStore
import com.abhi.ganasuno.data.MusicRecommendations
import com.abhi.ganasuno.data.Song
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class SimilarSongsSheet(
    private val activity: AppCompatActivity,
    private val seed: Song,
    private val fromPlayer: Boolean,
    private val queued: (String) -> Boolean,
    private val play: (Song) -> Unit,
    private val enqueue: (Song) -> Unit,
) {
    private val owner = LibraryStore.accountUid
    private val dialog = BottomSheetDialog(activity)
    private fun active() = dialog.isShowing && owner == LibraryStore.accountUid

    fun trackChanged(id: String?) {
        if (fromPlayer && seed.id != id) dismiss()
    }

    fun dismiss() = dialog.dismiss()

    fun show(source: String?, currentId: String?, onDismiss: () -> Unit) {
        val rows = PlaylistRows<Song>(Song::id, sameContents = Song::equals) { row, song ->
            row.bind(song.title, song.artist, song.thumb)
            fun updateQueueButton() {
                row.markAdded(queued(song.id), "queue") {
                    if (active()) {
                        enqueue(song)
                        updateQueueButton()
                    }
                }
                row.plus?.let { button ->
                    button.contentDescription = activity.getString(
                        if (button.isSelected) R.string.already_queued else R.string.queue_suggestion, song.title
                    )
                }
            }
            updateQueueButton()
            row.isFocusable = true
            row.contentDescription = activity.getString(R.string.play_suggestion, song.title, song.artist)
            row.setOnClickListener {
                if (active()) {
                    dismiss()
                    play(song)
                }
            }
        }
        val status = activity.playlistText(activity.getString(R.string.similar_loading), 14f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val padding = activity.playlistDp(16)
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GlassFeatureStyle.dialog(context)
            setPaddingRelative(padding, padding, padding, padding)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(context.playlistText(context.getString(R.string.similar_songs), 24f, true).apply {
                    ViewCompat.setAccessibilityHeading(this, true)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                addView(context.playlistAction(R.drawable.ic_close, context.getString(R.string.close)).apply {
                    setOnClickListener { dismiss() }
                })
            })
            addView(context.playlistText(seed.title, 16f, true).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(status, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = padding })
            addView(RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                adapter = rows
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dialog.setContentView(panel, ViewGroup.LayoutParams(
            -1, activity.playlistDp((activity.resources.configuration.screenHeightDp * .8f).toInt())
        ))
        dialog.show()
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        val request = activity.lifecycleScope.launch {
            try {
                val tracks = MusicRecommendations.similar(activity, seed, source, setOfNotNull(currentId), 20)
                if (!active()) return@launch
                status.setText(if (tracks.isEmpty()) R.string.similar_empty else R.string.similar_hint)
                rows.submitList(tracks)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (active()) status.setText(R.string.similar_error)
            }
        }
        dialog.setOnDismissListener {
            request.cancel()
            onDismiss()
        }
    }
}
