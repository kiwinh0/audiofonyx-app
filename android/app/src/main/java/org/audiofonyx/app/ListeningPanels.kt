package org.audiofonyx.app

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Surface
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import org.audiofonyx.app.playback.ListeningEntry
import org.audiofonyx.app.playback.voiceKey
import androidx.compose.material3.Switch
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.DownloadStatus
import org.audiofonyx.app.playback.BatchStatus
import org.audiofonyx.app.playback.DownloadInventory
import org.audiofonyx.app.playback.DownloadSpace
import org.audiofonyx.app.playback.isInProgress
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiTrackPage
import java.util.Date

internal val LocalListeningAccount = compositionLocalOf<Pair<AudiofonyxApplication, SavedAudioAccount>?>(defaultFactory = { null })

@Composable
internal fun ListeningHistory(
    app: AudiofonyxApplication, account: SavedAudioAccount, offline: Boolean, canEditQueue: Boolean,
    play: (FfiTrack) -> Unit, playCollection: (List<FfiTrack>, Int) -> Unit,
) {
    val context = LocalContext.current
    val date = remember(context) { android.text.format.DateFormat.getDateFormat(context) }
    val time = remember(context) { android.text.format.DateFormat.getTimeFormat(context) }
    val version by app.localListening.version.collectAsState()
    val storage = if (offline) app.downloads.storageRevision.collectAsState().value else null
    val scope = rememberCoroutineScope()
    var entries by remember(account, offline) { mutableStateOf<List<ListeningEntry>?>(null) }
    var next by remember(account, offline) { mutableStateOf<UInt?>(null) }
    var capped by remember(account, offline) { mutableStateOf(false) }
    var localFallback by remember(account, offline) { mutableStateOf(false) }
    var failed by remember(account, offline) { mutableStateOf(false) }
    var loadingMore by remember(account, offline) { mutableStateOf(false) }
    var generation by remember(account, offline) { mutableIntStateOf(0) }
    var retry by remember(account, offline) { mutableIntStateOf(0) }
    LaunchedEffect(account, offline, version, storage, retry) {
        generation++
        loadingMore = false
        failed = false
        localFallback = false
        capped = false
        next = null
        entries = try {
            val page = withContext(Dispatchers.IO) {
                if (offline) {
                    val available = mutableMapOf<String, Boolean>()
                    val local = app.localListening.history(account).filter { entry ->
                        available.getOrPut(entry.track.id) { app.downloadFiles.audio(account, entry.track) != null }
                    }
                    AudiofonyxApplication.ListeningPage(local, null, false)
                } else app.historyPageFor(account, 0u)
            }
            next = page.next
            capped = page.capped
            page.entries
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: CoreException.ServerUnreachable) {
            localFallback = true
            withContext(Dispatchers.IO) { app.localListening.history(account) }
        } catch (_: Exception) {
            failed = true
            emptyList()
        }
    }

    val loaded = entries
    if (loaded == null) {
        Notice(uiText(R.string.ui_browse_loading_history), busy = true)
        return
    }
    if (localFallback) Notice(uiText(R.string.ui_browse_history_fallback))
    if (capped) SettingHint(uiText(R.string.ui_browse_history_cap))
    if (failed && loaded.isEmpty()) {
        Notice(uiText(R.string.ui_browse_history_error), error = true)
        TextButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry)) }
        return
    }
    if (loaded.isEmpty() && next == null) {
        EmptyState(R.drawable.ic_car_recent, uiText(R.string.ui_browse_history_empty), if (offline)
            uiText(R.string.ui_browse_download_history_empty)
        else uiText(R.string.ui_browse_history_empty_hint))
        return
    }

    var query by remember(account) { mutableStateOf("") }
    val fields = remember(loaded) {
        loaded.map { (track, _) -> voiceKey(listOfNotNull(track.title, track.artist, track.album).joinToString(" ")) }
    }
    val term = remember(query) { voiceKey(query) }
    val results = remember(loaded, term) {
        val words = term.split(' ')
        loaded.filterIndexed { index, _ -> words.all { it in fields[index] } }
    }
    FindField(query, uiText(R.string.ui_browse_history_query), { query = it })
    if (results.isEmpty()) Notice(uiText(R.string.ui_browse_history_no_matches))
    else {
        val music = remember(results) { results.map { it.track }.filter(ListeningKind.Music::accepts) }
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (results.size == 1) uiText(R.string.ui_browse_history_one_play) else uiText(R.string.ui_browse_plays_newest, results.size),
                Modifier.weight(1f).padding(end = 8.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (music.isNotEmpty()) FilledTonalButton(onClick = { playCollection(music, 0) }, enabled = canEditQueue) {
                Text(when {
                    music.size < results.size -> uiText(R.string.ui_browse_play_music)
                    term.isEmpty() -> uiText(R.string.ui_browse_play_history)
                    else -> uiText(R.string.ui_browse_play_results)
                })
            }
        }
        key(term) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current)) {
                items(results) { entry ->
                    val played = Date(entry.playedAt)
                    LibraryRow(if (ListeningKind.Podcasts.accepts(entry.track)) R.drawable.ic_podcast else R.drawable.ic_play,
                        entry.track.title,
                        listOfNotNull(entry.track.artist, date.format(played), time.format(played), entry.track.album)
                            .filter(String::isNotBlank).joinToString(" · "), enabled = canEditQueue,
                        artwork = { TrackThumbnail(app, account, entry.track) },
                    ) { play(entry.track) }
                }
            }
        }
    }
    next?.let { offset ->
        if (failed) Notice(uiText(R.string.ui_browse_history_load_more_failed), error = true)
        OutlinedButton(enabled = !loadingMore, onClick = {
            val current = generation
            loadingMore = true
            failed = false
            scope.launch {
                try {
                    val page = withContext(Dispatchers.IO) { app.historyPageFor(account, offset) }
                    if (generation == current) {
                        val previous = entries.orEmpty()
                        val seen = previous.mapNotNull { it.serverEntryId }.toHashSet()
                        entries = previous + page.entries.filter { it.serverEntryId == null || seen.add(it.serverEntryId) }
                        next = page.next?.takeIf { it > offset }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (generation == current) failed = true
                } finally {
                    if (generation == current) loadingMore = false
                }
            }
        }) { Text(if (loadingMore) uiText(R.string.ui_browse_loading) else uiText(R.string.ui_browse_load_more_plays)) }
    }
}

private enum class ListeningKind(private val labelRes: Int) {
    All(R.string.ui_browse_all), Music(R.string.ui_browse_music), Podcasts(R.string.ui_podcasts);

    val label: String get() = uiText(labelRes)

    fun accepts(track: FfiTrack): Boolean = this == All || (this == Podcasts) == (track.releaseKind == "podcast")
}

@Composable
internal fun DownloadsLibrary(
    app: AudiofonyxApplication, account: SavedAudioAccount, offline: Boolean,
    play: (List<FfiTrack>, Int) -> Unit,
) {
    val versions by app.downloads.status.collectAsState()
    val current = remember(versions, account) { versions.filterKeys { it.first == account.accountId } }
    val revision by app.downloads.storageRevision.collectAsState()
    val inventory by produceState<DownloadInventory?>(null, account, revision) {
        value = withContext(Dispatchers.IO) { app.downloadFiles.inventory(account) }
    }
    val tracks = inventory?.saved.orEmpty()
    val pending = inventory?.pending.orEmpty()
    val scope = rememberCoroutineScope()
    var failed by remember(account) { mutableStateOf(false) }
    var removingTrack by remember(account) { mutableStateOf<FfiTrack?>(null) }
    var removingAll by remember(account) { mutableStateOf(false) }
    var orderBySize by remember(account) { mutableStateOf(false) }
    fun remove(change: suspend () -> Unit) {
        scope.launch {
            failed = false
            try {
                withContext(Dispatchers.IO) { change() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
    }
    var query by remember(account) { mutableStateOf("") }
    val term = remember(query) { voiceKey(query) }
    val words = remember(term) { term.split(' ') }
    fun matches(track: FfiTrack): Boolean {
        if (term.isEmpty()) return true
        val text = voiceKey(listOfNotNull(track.title, track.artist, track.album).joinToString(" "))
        return words.all { it in text }
    }
    DownloadPreferences(app, account, inventory?.space) { removingAll = true }
    removingTrack?.let { track ->
        val complete = tracks.any { it.first.id == track.id }
        AlertDialog(
            onDismissRequest = { removingTrack = null },
            title = { Text(if (complete) uiText(R.string.ui_browse_remove_download) else uiText(R.string.ui_browse_discard_download)) },
            text = { Text(if (complete) uiText(R.string.ui_browse_remove_local_copy, track.title)
                else uiText(R.string.ui_browse_discard_track_partial, track.title)) },
            dismissButton = { TextButton(onClick = { removingTrack = null }) { Text(uiText(R.string.ui_cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    removingTrack = null
                    remove { app.downloads.remove(account, track) }
                }) { Text(uiText(R.string.ui_remove), color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    if (removingAll) {
        AlertDialog(
            onDismissRequest = { removingAll = false },
            title = { Text(uiText(R.string.ui_browse_remove_all_downloads)) },
            text = { Text(uiText(R.string.ui_browse_clear_account_downloads_body, account.displayName)) },
            dismissButton = { TextButton(onClick = { removingAll = false }) { Text(uiText(R.string.ui_cancel)) } },
            confirmButton = {
                TextButton(onClick = {
                    removingAll = false
                    remove { app.downloads.clear(account) }
                }) { Text(uiText(R.string.ui_browse_clear_downloads)) }
            },
        )
    }
    val allPending = (pending + current.keys.mapNotNull(app.downloads::pendingTrack)).distinctBy { it.id }
        .filter { current[account.accountId to it.id] != DownloadStatus.Complete }
    val mixed = remember(tracks, allPending) {
        val content = tracks.asSequence().map { it.first } + allPending.asSequence()
        content.any(ListeningKind.Music::accepts) && content.any(ListeningKind.Podcasts::accepts)
    }
    var kind by remember(account, mixed) { mutableStateOf(ListeningKind.All) }
    val pendingTracks = remember(allPending, term, kind) { allPending.filter { kind.accepts(it) && matches(it) } }
    val canTransfer = !offline
    val ordered = remember(tracks, term, orderBySize, kind) {
        val visible = tracks.filter { kind.accepts(it.first) && matches(it.first) }
        if (orderBySize) visible.sortedByDescending { it.second } else visible
    }
    val resumable = pendingTracks.filter {
        val status = current[account.accountId to it.id]
        !status.isInProgress()
    }
    if (inventory == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (tracks.isEmpty() && allPending.isEmpty() && query.isEmpty()) {
        EmptyState(R.drawable.ic_car_download, uiText(R.string.ui_browse_no_downloads), uiText(R.string.ui_browse_save_offline_hint))
    }
    if (tracks.isNotEmpty() || allPending.isNotEmpty() || query.isNotEmpty()) {
        FindField(query, uiText(R.string.ui_browse_history_query), { query = it })
        if (mixed) Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.End) {
            ChoiceButton(kind.label, ListeningKind.entries.map { it to it.label }) { kind = it }
        }
        if (term.isNotEmpty() && ordered.isEmpty() && pendingTracks.isEmpty()) {
            Notice(uiText(R.string.ui_browse_no_matching_downloads))
        } else if ((term.isNotEmpty() || kind != ListeningKind.All) && ordered.isNotEmpty()) {
            val bytes = remember(ordered) { ordered.sumOf { it.second } }
            SettingHint(uiText(R.string.ui_browse_available_download_size, android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes)))
        }
    }
    if (offline && pendingTracks.isNotEmpty()) {
        SettingHint(uiText(R.string.ui_browse_pending_download_resume))
    } else if (resumable.isNotEmpty()) {
        FilledTonalButton(onClick = { app.downloads.resume(account, resumable) }, enabled = canTransfer) {
            Text(if (term.isEmpty()) uiText(R.string.ui_browse_resume_pending, resumable.size) else uiText(R.string.ui_browse_resume_matching, resumable.size))
        }
    }
    if (failed) Text(uiText(R.string.ui_browse_delete_file_failed), color = MaterialTheme.colorScheme.error)
    if (tracks.size > 1) {
        BinaryChoice(uiText(R.string.ui_browse_sort_by_title), uiText(R.string.ui_browse_sort_by_size), orderBySize, true) { orderBySize = it }
    }
    val playlist = remember(ordered) { ordered.map { it.first }.filter(ListeningKind.Music::accepts) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(term, orderBySize, kind) { list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current), state = list) {
        if (pendingTracks.isNotEmpty()) item { SectionHeading(uiText(R.string.ui_browse_pending_downloads, pendingTracks.size)) }
        items(pendingTracks, key = { "pending:${it.id}" }) { track ->
            val status = current[account.accountId to track.id]
            val active = status.isInProgress()
            val detail = when (status) {
                is DownloadStatus.Running -> status.percent?.let { uiText(R.string.ui_browse_transfer_progress, it) } ?: uiText(R.string.ui_downloading)
                DownloadStatus.Queued -> uiText(R.string.ui_download_queued)
                DownloadStatus.WaitingForWifi -> uiText(R.string.ui_download_waiting_wifi)
                DownloadStatus.QualityUnavailable -> uiText(R.string.ui_download_unsupported_quality)
                is DownloadStatus.Failed -> downloadFailureText(status.reason, R.string.ui_browse_download_interrupted)
                else -> uiText(R.string.ui_browse_download_paused)
            }
            Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = MaterialTheme.shapes.large,
                color = card()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(track.title, style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    track.artist?.takeIf(String::isNotBlank)?.let { SettingHint(it) }
                    if (!active) inventory?.partials?.get(track.id)?.let { part ->
                        val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, part.bytes)
                        SettingHint(uiText(R.string.ui_browse_partial_size_quality, size, part.quality?.label ?: uiText(R.string.ui_browse_quality_unknown)))
                    }
                    if (status is DownloadStatus.Running) {
                        val percent = status.percent
                        if (percent == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else LinearProgressIndicator(progress = { percent.coerceIn(0, 100) / 100f },
                            modifier = Modifier.fillMaxWidth())
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(detail, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                            color = if (status is DownloadStatus.Failed) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant)
                        if (active) {
                            TextButton(onClick = { app.downloads.cancel(account, track) }) { Text(uiText(R.string.ui_pause)) }
                        } else {
                            FilledTonalButton(onClick = { app.downloads.start(account, track) }, enabled = canTransfer) {
                                Text(uiText(R.string.ui_browse_resume))
                            }
                            PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_browse_remove_named_download, track.title)) {
                                removingTrack = track
                            }
                        }
                    }
                }
            }
        }
        if (ordered.isNotEmpty()) item { SectionHeading(uiText(R.string.ui_browse_offline_items, ordered.size)) }
        items(ordered, key = { row -> "saved:${row.first.id}" }) { (track, bytes) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val size = android.text.format.Formatter.formatShortFileSize(LocalContext.current, bytes)
                val episode = ListeningKind.Podcasts.accepts(track)
                Row(Modifier.weight(1f).clickable(onClickLabel = uiText(R.string.ui_play)) {
                    if (episode) play(listOf(track), 0)
                    else play(playlist, playlist.indexOfFirst { it.id == track.id })
                }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TrackThumbnail(app, account, track)
                    Column(Modifier.weight(1f)) {
                        Text(track.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        SettingHint(listOfNotNull("Podcast".takeIf { mixed && episode && kind == ListeningKind.All }, track.artist, size).joinToString(" · "))
                    }
                }
                PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_browse_remove_named_download, track.title)) {
                    removingTrack = track
                }
            }
        }
    }
}


@Composable
internal fun DownloadPreferences(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    storage: DownloadSpace?,
    clear: (() -> Unit)?,
) {
    val context = LocalContext.current
    val settings by app.downloadSettings.state.collectAsState()
    val choices = app.downloadQualities(account)
    var expanded by remember(account) { mutableStateOf(false) }
    val detail = storage?.let { space ->
        val used = android.text.format.Formatter.formatShortFileSize(context, space.used)
        val available = android.text.format.Formatter.formatShortFileSize(context, space.available)
        uiText(R.string.ui_browse_storage_use, used, available)
    } ?: uiText(R.string.ui_browse_download_network_storage)
    PreferenceRow(uiText(R.string.ui_browse_download_settings), detail, expanded, R.drawable.ic_car_download) {
        expanded = !expanded
    }
    if (!expanded) return
    storage?.let { space ->
        fun size(bytes: Long) = android.text.format.Formatter.formatShortFileSize(context, bytes)
        SettingValue(uiText(R.string.ui_browse_complete_songs), size(space.complete))
        SettingValue(uiText(R.string.ui_browse_partial_files), size(space.partial))
        val other = space.used - space.complete - space.partial
        if (other > 0) SettingValue(uiText(R.string.ui_browse_other_files), size(other))
        SettingValue(uiText(R.string.ui_browse_available_on_device), size(space.available))
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(uiText(R.string.ui_browse_download_wifi_only), Modifier.weight(1f))
        Switch(checked = settings.wifiOnly, onCheckedChange = app.downloadSettings::setWifiOnly,
            modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_browse_download_wifi_only) })
    }
    PlaybackChoice(uiText(R.string.ui_browse_download_quality), settings.quality, org.audiofonyx.app.playback.DownloadQuality.entries,
        { it.label }, choices::contains) { app.downloadSettings.setQuality(it) }
    SettingHint(uiText(R.string.ui_browse_partial_quality_hint))
    if (settings.quality !in choices) {
        Text(uiText(R.string.ui_browse_available_quality_hint), color = MaterialTheme.colorScheme.error)
    }
    if (clear != null) TextButton(onClick = clear, enabled = storage?.used?.let { it > 0 } == true) { Text(uiText(R.string.ui_browse_clear_account_downloads), color = MaterialTheme.colorScheme.error) }
}

private class BatchView(val label: String, val enabled: Boolean, val saved: Pair<Int, Int>?, val started: Boolean, val problem: String?)

@Composable
private fun batchView(app: AudiofonyxApplication, account: SavedAudioAccount, id: String, label: String): BatchView {
    val batches by app.downloads.batchStatus.collectAsState()
    val statuses by app.downloads.status.collectAsState()
    val batch = batches[account.accountId to id]
    val ready = batch as? BatchStatus.Ready
    val complete = ready?.trackIds?.count { statuses[account.accountId to it] == DownloadStatus.Complete } ?: 0
    val busy = ready?.trackIds?.any { statuses[account.accountId to it].isInProgress() } == true
    val finished = ready != null && complete == ready.trackIds.size
    return BatchView(
        label = when {
            batch == BatchStatus.Preparing -> uiText(R.string.ui_browse_tracks_preparing)
            batch == BatchStatus.WaitingForWifi || ready?.trackIds?.any { statuses[account.accountId to it] == DownloadStatus.WaitingForWifi } == true -> uiText(R.string.ui_download_waiting_wifi)
            busy -> uiText(R.string.ui_downloading)
            finished -> uiText(R.string.ui_browse_download_complete)
            ready != null -> uiText(R.string.ui_browse_download_continue)
            else -> label
        },
        enabled = batch != BatchStatus.Preparing && batch != BatchStatus.WaitingForWifi && !busy && !finished,
        saved = ready?.trackIds?.size?.takeIf { it > 0 }?.let { complete to it },
        started = batch != null,
        problem = when (batch) {
            BatchStatus.Empty -> uiText(R.string.ui_browse_no_downloadable_tracks)
            BatchStatus.Failed -> uiText(R.string.ui_browse_prepare_download_failed)
            else -> null
        },
    )
}

@Composable
internal fun RowScope.CollectionDownloadAction(
    app: AudiofonyxApplication, account: SavedAudioAccount, id: String, label: String, index: Int, count: Int,
    load: suspend (UInt, UInt) -> FfiTrackPage,
) {
    val batch = batchView(app, account, id, label)
    ConnectedAction(R.drawable.ic_car_download, batch.label, index, count, enabled = batch.enabled) {
        app.downloads.startBatch(account, id, load)
    }
}

/** Nothing until the download has been asked for; then how it goes. */
@Composable
internal fun CollectionDownloadStatus(app: AudiofonyxApplication, account: SavedAudioAccount, id: String, label: String) {
    val batch = batchView(app, account, id, label)
    if (!batch.started) return
    batch.problem?.let { SettingHint(it); return }
    SettingHint(batch.label)
    batch.saved?.let { (complete, total) ->
        LinearProgressIndicator(progress = { complete.toFloat() / total },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        SettingHint(uiText(R.string.ui_browse_downloads_saved_count, complete, total))
    }
}
