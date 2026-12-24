package org.audiofonyx.app.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.FfiTrackPage
import java.io.File

internal enum class DownloadFailure { Space, Network, Server, Unknown }

/** Below this, a write that failed did so for lack of room. */
private const val MINIMUM_FREE_BYTES = 8L * 1024 * 1024

private fun downloadFailure(problem: Exception, folder: File): DownloadFailure = when (problem) {
    is java.io.IOException ->
        if (problem.message?.contains("ENOSPC") == true || folder.usableSpace in 1 until MINIMUM_FREE_BYTES) DownloadFailure.Space
        else DownloadFailure.Network
    // The transfer refuses an answer that is not the expected audio.
    is IllegalStateException -> DownloadFailure.Server
    else -> DownloadFailure.Unknown
}

internal sealed interface DownloadStatus {
    data object WaitingForWifi : DownloadStatus
    data object QualityUnavailable : DownloadStatus
    data object Queued : DownloadStatus
    data class Running(val percent: Int?) : DownloadStatus
    data object Complete : DownloadStatus
    data class Failed(val reason: DownloadFailure = DownloadFailure.Unknown) : DownloadStatus
    data object Paused : DownloadStatus
}

private val RETRY_DELAYS_MS = longArrayOf(2_000, 5_000, 15_000)

internal class OfflineDownloads(
    private val files: DownloadFiles,
    private val settings: DownloadSettings,
    private val isActiveAccount: (SavedAudioAccount) -> Boolean,
    private val transfer: suspend (SavedAudioAccount, FfiTrack, File, DownloadQuality, DownloadNetwork, (Int?) -> Unit) -> Unit,
    private val onActive: () -> Unit = {},
    private val onFailure: () -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val transfers = Semaphore(2)
    private val planning = mutableMapOf<Pair<String, String>, Job>()
    private val clearingAccounts = mutableSetOf<String>()
    private val removing = mutableSetOf<Pair<String, String>>()
    private val jobs = mutableMapOf<Pair<String, String>, Job>()
    private val tracks = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, FfiTrack>()
    private val versions = MutableStateFlow<Map<Pair<String, String>, DownloadStatus>>(emptyMap())
    val status = versions.asStateFlow()
    private val storageChanges = MutableStateFlow(0)
    val storageRevision = storageChanges.asStateFlow()

    private fun storageChanged() { storageChanges.update { it + 1 } }

    @Synchronized
    fun pendingTrack(key: Pair<String, String>): FfiTrack? = tracks[key]

    private val batches = MutableStateFlow<Map<Pair<String, String>, BatchStatus>>(emptyMap())
    val batchStatus = batches.asStateFlow()

    @Synchronized
    fun startBatch(
        account: SavedAudioAccount,
        collectionId: String,
        load: suspend (UInt, UInt) -> FfiTrackPage,
    ) {
        val key = account.accountId to collectionId
        if (!isActiveAccount(account) || account.accountId in clearingAccounts || key in planning) return
        setBatch(key, BatchStatus.Preparing)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val input = collectCollection { start, limit ->
                    if (!settings.network().allowed && settings.state.value.wifiOnly) setBatch(key, BatchStatus.WaitingForWifi)
                    settings.awaitNetwork()
                    setBatch(key, BatchStatus.Preparing)
                    check(isActiveAccount(account))
                    load(start, limit)
                }
                val entries = input.distinctBy { it.id }
                check(entries.all(account::owns))
                if (entries.isEmpty()) {
                    setBatch(key, BatchStatus.Empty)
                    return@launch
                }
                check(isActiveAccount(account))
                val pending = entries.filter { files.audio(account, it) == null }
                // Persist the whole selection before starting any transfers.
                pending.forEach { track ->
                    ensureActive()
                    files.markPending(account, track)
                }
                check(isActiveAccount(account))
                val pendingIds = pending.mapTo(hashSetOf()) { it.id }
                var refreshed = false
                for (track in entries) {
                    if (track.id in pendingIds) continue
                    ensureActive()
                    if (files.refreshOrder(account, track)) refreshed = true
                    update(key(account, track), DownloadStatus.Complete)
                }
                if (refreshed) storageChanged()
                pending.forEach { start(account, it) }
                setBatch(key, BatchStatus.Ready(entries.map { it.id }))
            } catch (cancelled: CancellationException) {
                setBatch(key, null)
                throw cancelled
            } catch (_: Exception) {
                setBatch(key, BatchStatus.Failed)
            }
        }
        planning[key] = job
        job.invokeOnCompletion { synchronized(this) { planning.remove(key) } }
        job.start()
    }

    private fun setBatch(key: Pair<String, String>, state: BatchStatus?) {
        batches.update { if (state == null) it - key else it + (key to state) }
    }

    fun resume(account: SavedAudioAccount, tracks: List<FfiTrack>) {
        tracks.forEach { start(account, it) }
    }

    /** Continues what was cut off by losing the process or the connection, not what the user paused. */
    fun resumeInterrupted(account: SavedAudioAccount) {
        files.inventory(account).pending
            .filterNot { pausedMarker(account, it).exists() }
            .forEach { start(account, it) }
    }

    private fun pausedMarker(account: SavedAudioAccount, track: FfiTrack) =
        File(files.trackDirectory(account, track), "audio.paused")

    @Synchronized
    fun start(account: SavedAudioAccount, track: FfiTrack) {
        if (!isActiveAccount(account) || !account.owns(track)) return
        val key = key(account, track)
        if (account.accountId in clearingAccounts || key in jobs || key in removing) return
        pausedMarker(account, track).delete()
        tracks[key] = track
        update(key, DownloadStatus.Queued)
        onActive()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val folder = files.trackDirectory(account, track)
            val partial = File(folder, "audio.part")
            try {
                if (files.audio(account, track) != null) {
                    if (files.refreshOrder(account, track)) storageChanged()
                    update(key, DownloadStatus.Complete)
                    return@launch
                }
                files.markPending(account, track)
                val qualityFile = File(folder, "audio.quality")
                var retries = 0
                while (true) {
                    if (!settings.network().allowed) {
                        update(key, if (settings.state.value.wifiOnly) DownloadStatus.WaitingForWifi else DownloadStatus.Queued)
                    }
                    val network = settings.awaitNetwork()
                    try {
                        transfers.withPermit {
                            check(isActiveAccount(account))
                            if (settings.network() != network) throw DownloadNetworkChanged()
                            // A partial file and its validator belong to one encoding.
                            val quality = if (partial.length() > 0) {
                                savedQuality(folder) ?: throw DownloadQualityUnavailable()
                            } else {
                                val selected = if (track.releaseKind == "podcast") DownloadQuality.Original else settings.state.value.quality
                                val validator = File(folder, "audio.validator")
                                check(validator.delete() || !validator.exists())
                                qualityFile.writeText(selected.name)
                                selected
                            }
                            update(key, DownloadStatus.Running(null))
                            transfer(account, track, partial, quality, network) { update(key, DownloadStatus.Running(it)) }
                            ensureActive()
                            check(partial.renameTo(File(folder, "audio")))
                            File(folder, "audio.validator").delete()
                        }
                        break
                    } catch (_: DownloadNetworkChanged) {
                        continue
                    } catch (failure: java.io.IOException) {
                        // The network can blink and be back before anyone looks.
                        if (settings.network() == network) {
                            if (retries == RETRY_DELAYS_MS.size) throw failure
                            delay(RETRY_DELAYS_MS[retries++])
                        }
                    }
                }
                update(key, DownloadStatus.Complete)
            } catch (cancelled: CancellationException) {
                update(key, DownloadStatus.Paused)
                throw cancelled
            } catch (_: DownloadQualityUnavailable) {
                update(key, DownloadStatus.QualityUnavailable)
            } catch (problem: Exception) {
                update(key, DownloadStatus.Failed(downloadFailure(problem, folder)))
                onFailure()
            } finally {
                storageChanged()
            }
        }
        jobs[key] = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                if (cause is CancellationException && versions.value[key] == DownloadStatus.Queued) {
                    update(key, DownloadStatus.Paused)
                }
                jobs.remove(key)
            }
        }
        job.start()
    }

    @Synchronized
    fun cancel(account: SavedAudioAccount, track: FfiTrack) {
        val job = jobs[key(account, track)] ?: return
        runCatching { pausedMarker(account, track).createNewFile() }
        job.cancel()
    }

    suspend fun remove(account: SavedAudioAccount, track: FfiTrack) {
        val key = key(account, track)
        val job = synchronized(this) {
            if (!removing.add(key)) return
            jobs[key]
        }
        try {
            job?.let { it.cancel(); it.join() }
            check(files.trackDirectory(account, track).deleteRecursively())
            update(key, null)
            storageChanged()
        } finally {
            synchronized(this) { removing.remove(key) }
        }
    }

    suspend fun cancelAccount(account: SavedAudioAccount) {
        val plans = synchronized(this) {
            planning.filterKeys { it.first == account.accountId }.values.toList()
        }
        plans.forEach(Job::cancel)
        plans.joinAll()
        val pending = synchronized(this) { jobs.filterKeys { it.first == account.accountId }.values.toList() }
        pending.forEach(Job::cancel)
        pending.joinAll()
    }

    suspend fun clear(account: SavedAudioAccount) {
        synchronized(this) { if (!clearingAccounts.add(account.accountId)) return }
        try {
            cancelAccount(account)
            check(files.directory(account).deleteRecursively())
            versions.update { entries -> entries.filterKeys { it.first != account.accountId } }
            tracks.keys.removeAll { it.first == account.accountId }
            batches.update { entries -> entries.filterKeys { it.first != account.accountId } }
        } finally {
            synchronized(this) { clearingAccounts.remove(account.accountId) }
            storageChanged()
        }
    }

    private fun update(key: Pair<String, String>, value: DownloadStatus?) {
        if (value == null || value == DownloadStatus.Complete) tracks.remove(key)
        versions.update { if (value == null) it - key else it + (key to value) }
    }

    private fun key(account: SavedAudioAccount, track: FfiTrack) = account.accountId to track.id
}



internal sealed interface BatchStatus {
    data object WaitingForWifi : BatchStatus
    data object Preparing : BatchStatus
    data object Empty : BatchStatus
    data object Failed : BatchStatus
    data class Ready(val trackIds: List<String>) : BatchStatus
}

private suspend fun collectCollection(load: suspend (UInt, UInt) -> FfiTrackPage): List<FfiTrack> {
    val pageSize = 100u
    val entries = mutableListOf<FfiTrack>()
    var offset = 0u
    do {
        val page = load(offset, pageSize)
        entries += page.tracks
        val next = page.next ?: break
        check(next > offset)
        offset = next
    } while (true)
    return entries
}

internal fun DownloadStatus?.isInProgress(): Boolean =
    this == DownloadStatus.Queued || this == DownloadStatus.WaitingForWifi || this is DownloadStatus.Running
