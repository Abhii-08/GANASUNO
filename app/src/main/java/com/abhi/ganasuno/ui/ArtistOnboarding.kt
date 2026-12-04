package com.abhi.ganasuno.ui

import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.abhi.ganasuno.data.MusicArtist
import com.abhi.ganasuno.data.MusicPreferences
import com.abhi.ganasuno.data.ProfileAccounts
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal class ArtistOnboarding(
    private val activity: AppCompatActivity,
    private val accounts: () -> ProfileAccounts?,
    private val changed: () -> Unit,
    private val beforeOnboarding: () -> Unit,
    private val completedOnboarding: () -> Unit,
    private val report: (String) -> Unit,
) {
    private val preferences = MusicPreferences(activity)
    private var observed = false
    private var generation = 0L
    private var uid: String? = null
    private var foreground = false
    private var checking: Job? = null
    private var picker: ArtistPicker? = null
    private var offerOnboarding = false
    private var checked = false
    private var editRequested = false
    private var lastCheck: Long? = null

    fun artists(): List<MusicArtist> = preferences.cached(accounts()?.user?.uid)

    fun start() {
        foreground = true
        accountChanged()
        showPending()
    }

    fun stop() { foreground = false }

    fun dispose() {
        foreground = false
        checking?.cancel()
        picker?.dismiss()
    }

    fun accountChanged() {
        val account = accounts()?.user
        val newUid = account?.uid
        if (!observed || newUid != uid) {
            val wasObserved = observed
            observed = true
            generation++
            uid = newUid
            checked = false
            editRequested = false
            lastCheck = null
            offerOnboarding = false
            checking?.cancel()
            checking = null
            picker?.dismiss()
            if (wasObserved) changed()
        }
        if (account != null && !checked && checking == null && foreground &&
            lastCheck?.let { SystemClock.elapsedRealtime() - it < 30_000 } != true
        ) restore(account)
    }

    fun accountVerified() {
        val account = accounts()?.user ?: return
        if (!checked && foreground && checking == null) restore(account)
    }

    fun edit() {
        if (picker != null) return
        val account = accounts()?.user
        if (account != null && !checked && (checking != null || preferences.cached(account.uid).isEmpty())) {
            editRequested = true
            if (checking == null) restore(account)
            return
        }
        open(account, onboarding = false)
    }

    private fun restore(account: FirebaseUser) {
        val service = accounts() ?: return
        val version = generation
        val previous = preferences.cached(account.uid)
        lastCheck = SystemClock.elapsedRealtime()
        checking = activity.lifecycleScope.launch {
            val remote = try {
                preferences.restore(service, account)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                if (editRequested && version == generation) {
                    editRequested = false
                    if (previous.isNotEmpty() && foreground) open(account, onboarding = false)
                    else report("Could not check music preferences. Try again when online.")
                }
                return@launch
            } finally {
                if (version == generation) checking = null
            }
            if (version != generation || service.user?.uid != account.uid) return@launch
            checked = true
            val openEditor = editRequested
            editRequested = false
            if (remote.orEmpty() != previous) changed()
            if (remote == null) {
                offerOnboarding = true
                showPending()
            } else if (openEditor && foreground) {
                open(account, onboarding = false)
            }
        }
    }

    private fun showPending() {
        if (!foreground || !offerOnboarding || picker != null || activity.isFinishing) return
        val account = accounts()?.user ?: return
        if (account.uid != uid) return
        offerOnboarding = false
        beforeOnboarding()
        open(account, onboarding = true)
    }

    private fun open(account: FirebaseUser?, onboarding: Boolean) {
        val service = accounts()
        val version = generation
        ArtistPicker(activity, preferences.cached(account?.uid), onboarding,
            save = { preferences.save(service, account, it) },
            saved = {
                if (version == generation && accounts()?.user?.uid == account?.uid) {
                    checked = true
                    if (onboarding) completedOnboarding() else changed()
                }
            },
            closed = { picker = null },
        ).also {
            picker = it
            it.show()
        }
    }
}
