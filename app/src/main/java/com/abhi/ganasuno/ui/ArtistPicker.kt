package com.abhi.ganasuno.ui

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.abhi.ganasuno.R
import com.abhi.ganasuno.data.AccountMessage
import com.abhi.ganasuno.data.ArtistCatalogue
import com.abhi.ganasuno.data.ArtistSelection
import com.abhi.ganasuno.data.MusicArtist
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class ArtistPicker(
    private val activity: AppCompatActivity,
    initial: List<MusicArtist>,
    private val onboarding: Boolean,
    private val save: suspend (List<MusicArtist>) -> Unit,
    private val saved: () -> Unit,
    private val closed: () -> Unit,
) {
    private val selected = initial.associateByTo(linkedMapOf()) { it.id }
    private var results = emptyList<MusicArtist>()
    private var searchJob: Job? = null
    private var saveJob: Job? = null
    private var busy = false
    private var canDefer = false
    private var searchStatus = ""
    private val ice = ContextCompat.getColor(activity, R.color.ice_blue)
    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(8))
        isFocusableInTouchMode = true
    }
    private val count = text(14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val status = text(14).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val input = TextInputEditText(activity).apply {
        setSingleLine()
        filters = arrayOf(android.text.InputFilter.LengthFilter(100))
    }
    private val gridAdapter = ArtistAdapter()
    private val grid = RecyclerView(activity).apply {
        layoutManager = GridLayoutManager(activity, (activity.resources.configuration.screenWidthDp / 112).coerceIn(2, 4))
        adapter = gridAdapter
        itemAnimator = null
    }
    private val action = if (onboarding) "Continue" else "Save Changes"
    private val dialog = MaterialAlertDialogBuilder(activity)
        .setTitle(if (onboarding) "Choose your favourite artists" else "Edit Favourite Artists")
        .setBackground(GlassFeatureStyle.dialog(activity))
        .setView(panel)
        .setNegativeButton(if (onboarding) "Later" else "Cancel", null)
        .setPositiveButton(action, null)
        .create()

    fun show() {
        val search = TextInputLayout(activity).apply {
            hint = "Search artists"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
            addView(input)
        }
        panel.addView(search, LinearLayout.LayoutParams(-1, -2))
        panel.addView(count)
        panel.addView(status)
        panel.addView(grid, LinearLayout.LayoutParams(-1, 0, 1f))
        val retry = MaterialButton(activity).apply {
            text = "Retry artist search"
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { search(immediate = true) }
        }
        panel.addView(retry)
        retryView = retry
        dialog.setOnDismissListener {
            searchJob?.cancel()
            saveJob?.cancel()
            closed()
        }
        dialog.show()
        val availableHeight = (activity.resources.displayMetrics.heightPixels * .87f).toInt()
        dialog.window?.setLayout(-1, minOf(availableHeight, dp(550)))
        dialog.window?.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        )
        panel.requestFocus()
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).apply {
            setTextColor(ice)
            setOnClickListener { submit() }
        }
        input.doAfterTextChanged { search() }
        updateSelection()
        search(immediate = true)
    }

    fun dismiss() = dialog.dismiss()

    private lateinit var retryView: View

    private fun submit() {
        val artists = selected.values.toList()
        if (busy || !ArtistSelection.valid(artists)) return
        busy = true
        status.text = "Saving music preferences…"
        updateSelection()
        saveJob = activity.lifecycleScope.launch {
            try {
                save(artists)
                saveJob = null
                dialog.dismiss()
                saved()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                canDefer = true
                status.text = when {
                    error is AccountMessage -> error.message
                    error is FirebaseFirestoreException && error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        "Music preferences access was denied. Check account verification and Firestore settings."
                    else -> "Could not save music preferences. Check your connection and retry."
                }
            } finally {
                busy = false
                if (dialog.isShowing) updateSelection()
            }
        }
    }

    private fun search(immediate: Boolean = false) {
        searchJob?.cancel()
        val query = input.text.toString().trim()
        results = emptyList()
        refreshGrid()
        searchStatus = "Loading artists…"
        status.text = searchStatus
        retryView.visibility = View.GONE
        searchJob = activity.lifecycleScope.launch {
            if (!immediate) delay(350)
            try {
                results = if (query.isEmpty()) ArtistCatalogue.popular(activity, online()) else ArtistCatalogue.search(query)
                searchStatus = if (results.isEmpty()) "No artists found." else ""
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                searchStatus = if (online()) "Artist search is temporarily unavailable." else "You’re offline. Reconnect to find more artists."
                canDefer = true
                retryView.visibility = View.VISIBLE
                updateSelection()
            }
            if (!busy) status.text = searchStatus
            refreshGrid()
            grid.scrollToPosition(0)
        }
    }

    private fun online(): Boolean {
        val manager = activity.getSystemService(ConnectivityManager::class.java)
        return manager?.getNetworkCapabilities(manager.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }

    private fun updateSelection() {
        count.text = "${selected.size} of ${ArtistSelection.MAX} selected · Choose at least ${ArtistSelection.MIN}"
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).isEnabled =
            !busy && ArtistSelection.valid(selected.values.toList())
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).isEnabled = !busy && (!onboarding || canDefer)
        dialog.setCancelable(!busy && (!onboarding || canDefer))
        dialog.setCanceledOnTouchOutside(false)
        input.isEnabled = !busy
    }

    private fun refreshGrid() {
        gridAdapter.rows = (selected.values + results).distinctBy { it.id }
        gridAdapter.notifyDataSetChanged()
    }

    private fun toggle(artist: MusicArtist, position: Int) {
        if (busy) return
        if (selected.remove(artist.id) == null) {
            if (selected.size == ArtistSelection.MAX) {
                status.text = "You can select up to ${ArtistSelection.MAX} artists."
                return
            }
            selected[artist.id] = artist
        }
        status.text = searchStatus
        updateSelection()
        gridAdapter.notifyItemChanged(position)
    }

    private fun text(size: Int) = TextView(activity).apply {
        textSize = size.toFloat()
        setTextColor(GlassFeatureStyle.primary(activity))
        setPadding(dp(4), dp(5), dp(4), dp(5))
    }

    private fun dp(value: Int) = GlassFeatureStyle.dp(activity, value)

    private inner class ArtistAdapter : RecyclerView.Adapter<ArtistHolder>() {
        var rows = emptyList<MusicArtist>()

        override fun getItemCount() = rows.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ArtistHolder()
        override fun onBindViewHolder(holder: ArtistHolder, position: Int) = holder.bind(rows[position])
    }

    private inner class ArtistHolder : RecyclerView.ViewHolder(LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        layoutParams = RecyclerView.LayoutParams(-1, dp(124)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
        setPadding(dp(4), dp(4), dp(4), dp(4))
        isFocusable = true
        foreground = GlassFeatureStyle.ripple(activity, 18)
    }) {
        private val card = itemView as LinearLayout
        private val photo = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                color = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.glass_surface))
            }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val name = text(13).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTypeface(null, Typeface.BOLD)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        init {
            card.addView(photo, LinearLayout.LayoutParams(dp(62), dp(62)))
            card.addView(name, LinearLayout.LayoutParams(-1, -2))
        }

        fun bind(artist: MusicArtist) {
            val checked = artist.id in selected
            card.background = if (checked) GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(ContextCompat.getColor(activity, R.color.glass_surface))
                setStroke(dp(2), ice)
            } else GlassFeatureStyle.surface(activity, 18)
            card.isSelected = checked
            card.contentDescription = if (checked) "${artist.name}, selected" else artist.name
            name.text = if (checked) "✓ ${artist.name}" else artist.name
            ImageLoader.load(artist.photoURL, photo, R.drawable.ic_profile)
            card.setOnClickListener {
                val position = bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) {
                    toggle(artist, position)
                    card.animate().cancel()
                    card.scaleX = .97f
                    card.scaleY = .97f
                    card.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                }
            }
        }
    }
}
