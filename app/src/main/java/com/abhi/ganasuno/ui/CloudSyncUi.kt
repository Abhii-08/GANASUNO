package com.abhi.ganasuno.ui

import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.abhi.ganasuno.data.CloudLibrarySync
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.DateFormat
import java.util.Date

internal class CloudSyncUi(private val activity: AppCompatActivity, private val account: () -> String?) {
    private val panel = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        val padding = GlassFeatureStyle.dp(activity, 20)
        setPadding(padding, padding / 2, padding, padding)
    }
    private val status = label().apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val automatic = toggle("Automatic Cloud Sync") { CloudLibrarySync.preferences(automatic = it) }
    private val history = toggle("Sync listening history") { CloudLibrarySync.preferences(history = it) }
    private val search = toggle("Sync search history") { CloudLibrarySync.preferences(search = it) }
    private val sync = button("Sync Now", CloudLibrarySync::syncNow)
    private val merge = button("Merge existing local library") { confirmMerge() }
    private var rendering = false
    private val dialog = MaterialAlertDialogBuilder(activity)
        .setTitle("Cloud Sync")
        .setBackground(GlassFeatureStyle.dialog(activity))
        .setView(ScrollView(activity).apply { addView(panel) })
        .setPositiveButton("Close", null)
        .create()

    fun show() {
        dialog.setOnDismissListener { CloudLibrarySync.onStatusChanged = null }
        dialog.show()
        CloudLibrarySync.onStatusChanged = ::render
        render()
    }

    fun dismiss() = dialog.dismiss()

    private fun render() {
        val value = CloudLibrarySync.status()
        rendering = true
        val signedIn = value.uid != null
        automatic.isEnabled = signedIn
        history.isEnabled = signedIn
        search.isEnabled = signedIn
        automatic.isChecked = value.enabled
        history.isChecked = value.history
        search.isChecked = value.search
        sync.isEnabled = signedIn && value.state != "Syncing"
        merge.visibility = if (value.canMerge) View.VISIBLE else View.GONE
        val last = if (value.lastSuccess == 0L) "No confirmed sync yet" else DateFormat.getDateTimeInstance()
            .format(Date(value.lastSuccess))
        status.text = if (signedIn) listOfNotNull(
            "Signed in as ${account() ?: "your GANASUNO account"}",
            value.state,
            "Last successful sync: $last",
            "Pending changes: ${value.pending}",
            "Backup and restore: ${if (value.lastSuccess == 0L) "Awaiting first restore" else "Last transfer confirmed by Firestore"}",
            value.error,
        ).joinToString("\n") else "Sign in from Profile to synchronize your music library."
        rendering = false
    }

    private fun label() = TextView(activity).apply {
        textSize = 15f
        setTextColor(GlassFeatureStyle.primary(activity))
        setPadding(0, 0, 0, GlassFeatureStyle.dp(activity, 10))
        panel.addView(this)
    }

    private fun toggle(title: String, click: (Boolean) -> Unit) = MaterialSwitch(activity).apply {
        text = title
        minHeight = GlassFeatureStyle.dp(activity, 48)
        setOnCheckedChangeListener { _, checked -> if (!rendering) click(checked) }
        panel.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    private fun button(title: String, click: () -> Unit) = MaterialButton(activity).apply {
        text = title
        isAllCaps = false
        minHeight = GlassFeatureStyle.dp(activity, 48)
        setOnClickListener { click() }
        panel.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    private fun confirmMerge() {
        val uid = CloudLibrarySync.status().uid ?: return
        MaterialAlertDialogBuilder(activity)
            .setTitle("Merge the device’s existing library?")
            .setMessage("Continue only if this device library belongs to you. This adds supported playlists, favourites, and followed artists to the signed-in account. Listening and searches are included only if you enabled them. The original local library is kept.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Merge") { _, _ ->
                if (CloudLibrarySync.status().uid == uid) CloudLibrarySync.approveLegacyMerge()
            }.show()
    }
}
