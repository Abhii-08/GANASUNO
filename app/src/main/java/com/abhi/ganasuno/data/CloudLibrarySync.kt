package com.abhi.ganasuno.data

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.abhi.ganasuno.player.PlayerHub
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** One foreground signal listener. Offline mutations are committed with the local library before scheduling. */
internal object CloudLibrarySync {
    data class Status(
        val uid: String?, val enabled: Boolean, val history: Boolean, val search: Boolean,
        val pending: Int, val lastSuccess: Long, val state: String, val error: String?, val canMerge: Boolean,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val transport = Mutex()
    private var accounts: ProfileAccounts? = null
    private lateinit var appContext: Context
    private lateinit var network: ConnectivityManager
    private var registration: ListenerRegistration? = null
    private var runner: Job? = null
    private var timer: Job? = null
    private var foreground = false
    private var refreshRemote = false
    private var manualRequested = false
    private var failure: String? = null
    private var failures = 0
    @Volatile private var epoch = 0L
    @Volatile private var deleting = false
    private val ownNonces = linkedSetOf<String>()
    private var lastSignal: String? = null
    private var online = false
    var onAccountChanged: (() -> Unit)? = null
    var onLibraryChanged: (() -> Unit)? = null
    var onStatusChanged: (() -> Unit)? = null

    fun initialize(context: Context) {
        appContext = context.applicationContext
        network = context.getSystemService(ConnectivityManager::class.java)
        val app = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
        accounts = app?.let { ProfileAccounts(context, FirebaseAuth.getInstance(it)) }
        LibraryStore.activate(accounts?.user?.uid)
        accounts?.auth?.addAuthStateListener { refreshAccount() }
        LibraryStore.cloudChanged = { uid ->
            scope.launch {
                if (uid == LibraryStore.accountUid) {
                    publish()
                    schedule()
                    scheduleWake(uid)
                }
            }
        }
        online = connected()
        LibraryStore.accountUid?.let { scheduleWake(it) }
        network.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = connectionChanged()
            override fun onLost(network: Network) = connectionChanged()
        })
    }

    private fun connected() = network.getNetworkCapabilities(network.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

    private fun connectionChanged() {
        scope.launch {
            val connected = connected()
            if (connected == online) return@launch
            online = connected
            if (online) {
                failures = 0
                failure = null
                refreshRemote = true
                schedule(manual = manualRequested)
                LibraryStore.accountUid?.let { scheduleWake(it) }
            }
            publish()
        }
    }

    fun refreshAccount() {
        val current = accounts?.user?.uid
        if (current == LibraryStore.accountUid) return
        invalidate()
        appContext.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
        // Stop the old account's private queue before switching the library and queue namespaces.
        PlayerHub.player?.let { player -> player.pause(); player.clearMediaItems() }
        LibraryStore.activate(current)
        deleting = false
        refreshRemote = true
        attachSignal()
        onAccountChanged?.invoke()
        publish()
        schedule()
        current?.let { scheduleWake(it) }
    }

    fun foreground(value: Boolean) {
        foreground = value
        if (!value) {
            registration?.remove()
            registration = null
            timer?.cancel()
            timer = null
            return
        }
        refreshAccount()
        refreshRemote = true
        attachSignal()
        schedule()
    }

    private fun invalidate() {
        epoch++
        registration?.remove()
        registration = null
        timer?.cancel()
        timer = null
        runner?.cancel()
        runner = null
        lastSignal = null
        manualRequested = false
        failure = null
        failures = 0
    }

    private fun attachSignal() {
        registration?.remove()
        registration = null
        val service = accounts ?: return
        val user = service.user ?: return
        if (!foreground || deleting || LibraryStore.cloudState(user.uid) { it.enabled } != true) return
        val version = epoch
        registration = service.cloudRoot(user).collection("settings").document("cloudSyncState")
            .addSnapshotListener { snapshot, error ->
                if (version != epoch) return@addSnapshotListener
                if (error != null) {
                    failure = friendly(error)
                    publish()
                    return@addSnapshotListener
                }
                if (snapshot == null || snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) return@addSnapshotListener
                if (snapshot.getBoolean("deleting") == true) {
                    deleting = true
                    runner?.cancel()
                    failure = "Cloud account deletion is in progress."
                    publish()
                    return@addSnapshotListener
                }
                val nonce = snapshot.getString("nonce").orEmpty()
                val previous = lastSignal
                lastSignal = nonce
                if (previous != null && nonce != previous && synchronized(ownNonces) { nonce !in ownNonces }) {
                    refreshRemote = true
                    schedule()
                }
            }
    }

    fun status(): Status {
        val uid = LibraryStore.accountUid
        val local = uid?.let { LibraryStore.cloudState(it) { state ->
            Status(uid, state.enabled, state.history, state.search,
                state.operations(System.currentTimeMillis(), readyOnly = false).size, state.lastSuccess, "",
                failure ?: state.conflicts.takeIf { it > 0 }?.let { "Kept newer cloud versions for $it conflicting changes." },
                state.migration.isEmpty() && LibraryStore.hasLegacyLibrary())
        } }
        val value = local ?: Status(null, false, false, false, 0, 0, "", null, false)
        return value.copy(state = when {
            uid == null -> "Sign in to sync"
            runner?.isActive == true -> "Syncing"
            !online -> "Offline"
            failure != null -> "Sync Failed"
            value.pending > 0 -> "Pending Changes"
            !value.enabled -> "Automatic sync off"
            value.lastSuccess == 0L -> "Awaiting first sync"
            else -> "Synced"
        })
    }

    private fun publish() { onStatusChanged?.invoke() }

    fun preferences(automatic: Boolean? = null, history: Boolean? = null, search: Boolean? = null) {
        val uid = LibraryStore.accountUid ?: return
        invalidate()
        if (!LibraryStore.updateCloud(uid) {
            automatic?.let { enabled -> it.enabled = enabled }
            history?.let { enabled -> it.history = enabled; if (!enabled) it.discard(CloudLibraryPolicy.HISTORY) }
            search?.let { enabled -> it.search = enabled; if (!enabled) it.discard(CloudLibraryPolicy.SEARCH) }
        }) return
        LibraryStore.captureOptionalCloud(uid)
        refreshRemote = true
        attachSignal()
        schedule()
        scheduleWake(uid)
        publish()
    }

    fun approveLegacyMerge() {
        val uid = LibraryStore.accountUid ?: return
        if (LibraryStore.updateCloud(uid) { if (it.migration.isEmpty()) it.migration = "approved" }) syncNow()
    }

    fun syncNow() {
        failures = 0
        failure = null
        refreshRemote = true
        manualRequested = true
        schedule(manual = true, wait = 0)
        publish()
    }

    private fun schedule(manual: Boolean = false, wait: Long = 3000) {
        val uid = LibraryStore.accountUid ?: return
        if ((!foreground && !manual) || !online || deleting ||
            (!manual && LibraryStore.cloudState(uid) { it.enabled } != true) || failures >= MAX_ATTEMPTS) return
        if (runner?.isActive == true) return
        timer?.cancel()
        timer = scope.launch {
            delay(wait)
            launchRun(uid, manual)
        }
    }

    private fun scheduleWake(uid: String, wait: Long = 5000, replace: Boolean = false) {
        val scheduler = appContext.getSystemService(JobScheduler::class.java)
        val eligible = !deleting && failures < MAX_ATTEMPTS && LibraryStore.cloudState(uid) { state ->
            state.enabled && state.operations(System.currentTimeMillis(), readyOnly = false).isNotEmpty()
        } == true
        if (!eligible) {
            scheduler.cancel(JOB_ID)
            return
        }
        if (!replace && scheduler.getPendingJob(JOB_ID) != null) return
        val owner = PersistableBundle().apply { putString("owner", CloudLibraryPolicy.id(uid)) }
        scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(appContext, CloudLibraryJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(wait).setPersisted(true)
            .setExtras(owner).build())
    }

    fun runScheduled(owner: String, completed: () -> Unit): Job? {
        val uid = LibraryStore.accountUid ?: return null
        if (CloudLibraryPolicy.id(uid) != owner || !connected() || deleting || failures >= MAX_ATTEMPTS ||
            LibraryStore.cloudState(uid) { it.enabled } != true || runner?.isActive == true) return null
        timer?.cancel()
        return launchRun(uid, manual = false, completed = completed)
    }

    private fun launchRun(uid: String, manual: Boolean, completed: (() -> Unit)? = null): Job? {
        val service = accounts ?: return null
        val user = service.user?.takeIf { it.uid == uid } ?: return null
        val version = epoch
        val pull = refreshRemote
        refreshRemote = false
        runner = scope.launch {
            var clean = false
            try {
                val complete = withTimeoutOrNull(55_000L) {
                    transport.withLock {
                        withContext(Dispatchers.IO) { synchronize(service, user, version, pull) }
                    }
                    true
                }
                if (complete != true) throw AccountMessage("Cloud sync timed out. Pending changes are still on this device.")
                clean = true
                failures = 0
                failure = null
                onLibraryChanged?.invoke()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (epoch != version) return@launch
                refreshRemote = refreshRemote || pull
                failure = friendly(error)
                val code = (error as? FirebaseFirestoreException)?.code
                failures = if (code in setOf(
                    FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.UNAUTHENTICATED,
                    FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED, FirebaseFirestoreException.Code.FAILED_PRECONDITION,
                )) MAX_ATTEMPTS else failures + 1
                if (failures >= MAX_ATTEMPTS) {
                    appContext.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
                }
            } finally {
                completed?.invoke()
                if (epoch == version) {
                    runner = null
                    publish()
                    val now = System.currentTimeMillis()
                    val pending = LibraryStore.cloudState(uid) { it.operations(now) }.orEmpty()
                    if (!clean && failures in 1 until MAX_ATTEMPTS) {
                        val wait = 5000L shl (failures - 1)
                        schedule(manual, wait)
                        if (!foreground) scheduleWake(uid, wait, replace = completed != null)
                    } else if (clean && (refreshRemote || pending.isNotEmpty())) {
                        schedule(manual)
                        if (!foreground) scheduleWake(uid, replace = completed != null)
                    } else if (clean) {
                        manualRequested = false
                        if (LibraryStore.cloudState(uid) { it.operations(now, readyOnly = false).isNotEmpty() } == true) {
                            val wait = CloudLibraryPolicy.HISTORY_BUCKET - now % CloudLibraryPolicy.HISTORY_BUCKET + 1000
                            schedule(wait = wait)
                            scheduleWake(uid, wait, replace = completed != null)
                        } else appContext.getSystemService(JobScheduler::class.java).cancel(JOB_ID)
                    }
                }
            }
        }
        publish()
        return runner
    }

    private suspend fun synchronize(service: ProfileAccounts, user: FirebaseUser, version: Long, pull: Boolean) {
        val uid = user.uid
        fun active() {
            if (version != epoch || service.user?.uid != uid || LibraryStore.accountUid != uid || deleting) {
                throw CancellationException("Account sync changed")
            }
        }
        val remote = CloudLibraryRemote(service.cloudRoot(user), ::active)
        val now = System.currentTimeMillis()
        val collections = LibraryStore.cloudState(uid) { it.collections() }.orEmpty()
        var confirmedTransfer = false
        var conflicts = 0
        val buckets = CloudLibraryPolicy.Bucket.entries.filter {
            when (it) {
                CloudLibraryPolicy.Bucket.HISTORY -> CloudLibraryPolicy.HISTORY in collections
                CloudLibraryPolicy.Bucket.SEARCH -> CloudLibraryPolicy.SEARCH in collections
                else -> true
            }
        }
        if (pull) for (bucket in buckets) {
            val savedCursor = LibraryStore.cloudState(uid) { it.cursor(bucket.path) }.orEmpty()
            val cursor = if (bucket == CloudLibraryPolicy.Bucket.HISTORY && savedCursor.isEmpty())
                "${(now - CloudLibraryPolicy.HISTORY_WINDOW) / 1000}:0" else savedCursor
            var last: com.google.firebase.firestore.DocumentSnapshot? = null
            do {
                val page = remote.pull(bucket, cursor, last)
                confirmedTransfer = true
                active()
                if (page.cursor != null) check(LibraryStore.updateCloud(uid, materialize = page.rows.isNotEmpty()) { state ->
                    page.rows.forEach(state::receive)
                    state.pruneHistory(now)
                    state.cursor(bucket.path, page.cursor)
                })
                last = page.last
            } while (last != null)
        }
        active()
        if (pull && LibraryStore.cloudState(uid) { it.migration } == "approved") check(LibraryStore.mergeLegacy(uid))
        // Limit each pass and let large imports continue in debounced batches.
        for (batch in 0 until 5) {
            active()
            val operations = LibraryStore.cloudState(uid) { it.operations(now).take(CloudLibraryPolicy.BATCH) }.orEmpty()
            if (operations.isEmpty()) break
            val nonce = UUID.randomUUID().toString()
            synchronized(ownNonces) {
                ownNonces += nonce
                if (ownNonces.size > 32) ownNonces.remove(ownNonces.first())
            }
            val results = remote.write(operations, nonce)
            confirmedTransfer = true
            conflicts += results.count { (sent, result) -> result.operation != sent.token }
            check(LibraryStore.updateCloud(uid, materialize = true) { state ->
                results.forEach { (sent, result) -> state.acknowledge(sent, result) }
            })
        }
        active()
        if (CloudLibraryPolicy.HISTORY in collections && LibraryStore.cloudState(uid) { now - it.lastPrune > 86_400_000 } == true) {
            remote.pruneHistory(now - CloudLibraryPolicy.HISTORY_WINDOW - 86_400_000)
            check(LibraryStore.updateCloud(uid) { it.lastPrune = now })
        }
        check(LibraryStore.updateCloud(uid, materialize = true) {
            it.pruneHistory(now)
            if (confirmedTransfer) {
                it.lastSuccess = System.currentTimeMillis()
                it.conflicts = conflicts
            }
        })
    }

    suspend fun deleteAccountData(service: ProfileAccounts, account: FirebaseUser) {
        invalidate()
        deleting = true
        publish()
        val uid = account.uid
        transport.withLock {
            withContext(Dispatchers.IO) {
                val remote = CloudLibraryRemote(service.cloudRoot(account)) {
                    if (service.user?.uid != uid) throw CancellationException("Account changed")
                }
                check(withTimeoutOrNull(90_000L) { remote.erase(); true } == true)
            }
        }
    }

    private fun friendly(error: Exception): String = when ((error as? FirebaseFirestoreException)?.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED -> "Cloud access denied. Check the account and Firestore rules."
        FirebaseFirestoreException.Code.UNAUTHENTICATED -> "Sign in again to synchronize."
        FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> "Firestore quota or capacity was reached. Local changes are safe."
        FirebaseFirestoreException.Code.FAILED_PRECONDITION -> "Cloud sync configuration needs review."
        FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
            "Cloud service unavailable. Local changes are safe."
        else -> "Cloud sync could not finish. Local changes are safe."
    }

    private const val MAX_ATTEMPTS = 5
    private const val JOB_ID = 8717
}
