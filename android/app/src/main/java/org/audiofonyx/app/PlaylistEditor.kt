package org.audiofonyx.app

import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.app.playback.voiceKey
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.core.FfiMusicPlaylist
import org.audiofonyx.core.FfiPlaylistEntry
import org.audiofonyx.core.FfiPlaylistPermissions
import org.audiofonyx.core.FfiTrack

/** Four record covers in a square when the list spans enough of them, like the web. */
@Composable
private fun PlaylistCover(
    app: AudiofonyxApplication, account: SavedAudioAccount, playlist: FfiMusicPlaylist,
    covers: LruCache<String, ImageBitmap>, modifier: Modifier, maxPixels: Int,
) {
    val tracks = playlist.coverTrackIds
    if (tracks.size < 4) {
        AlbumCover(app, account, playlist.id, covers, modifier, CarArtKind.Playlist, maxPixels)
        return
    }
    Column(modifier.aspectRatio(1f)) {
        tracks.take(4).chunked(2).forEach { pair ->
            Row(Modifier.weight(1f)) {
                pair.forEach { id ->
                    AlbumCover(app, account, id, covers, Modifier.weight(1f).fillMaxHeight(),
                        CarArtKind.Track, maxPixels / 2)
                }
            }
        }
    }
}

@Composable
internal fun PlaylistLibrary(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    canEditQueue: Boolean,
    play: (List<FfiTrack>, Int) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
) {
    val revision by app.playlistRevision.collectAsState()
    var selected by remember(account) { mutableStateOf<FfiMusicPlaylist?>(null) }
    var creating by remember(account) { mutableStateOf(false) }
    var retry by remember(account) { mutableIntStateOf(0) }
    var lists by remember(account) { mutableStateOf(emptyList<FfiMusicPlaylist>()) }
    var loading by remember(account) { mutableStateOf(true) }
    var failed by remember(account) { mutableStateOf(false) }
    LaunchedEffect(account, revision, retry) {
        loading = true
        failed = false
        try {
            lists = app.browsePlaylists(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    val covers = remember(account, revision) { LruCache<String, ImageBitmap>(48) }
    val playlist = selected
    BackHandler(playlist != null) { selected = null }
    if (playlist != null) {
        TextButton(onClick = { selected = null }) { Text(uiText(R.string.ui_back_to_playlists)) }
        key(revision) {
            CollectionHeader(uiText(R.string.ui_playlist).uppercase(AppUiText.locale()), playlist.name, artwork = { modifier ->
                PlaylistCover(app, account, playlist, covers, modifier, 400)
            })
        }
        CollectionDownload(app, account, "playlist:${playlist.id}", uiText(R.string.ui_download_playlist)) { start, limit ->
            app.downloadCollectionPage(account, playlist.id, playlist = true, start, limit)
        }
        key(playlist.id) {
            PlaylistTracks(app, account, playlist, revision, canEditQueue, play, enqueue,
                renamed = { newId, name -> selected = playlist.copy(id = newId, name = name) },
                deleted = { selected = null })
        }
        return
    }

    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(uiText(R.string.ui_your_playlists), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (app.canManagePlaylists(account)) {
            Button(onClick = { creating = true }) { Text(uiText(R.string.ui_new_playlist)) }
        }
    }
    when {
        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        failed -> {
            Notice(uiText(R.string.ui_playlists_load_failed), error = true)
            androidx.compose.material3.OutlinedButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry)) }
        }
        lists.isEmpty() -> EmptyState(R.drawable.ic_car_playlist, uiText(R.string.ui_no_playlists),
            if (app.canManagePlaylists(account)) uiText(R.string.ui_playlists_create_help) else uiText(R.string.ui_playlists_server_help))
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        items(lists, key = { it.id }) { item ->
            Surface(onClick = { selected = item }, shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    key(revision) {
                        PlaylistCover(app, account, item, covers,
                            Modifier.size(62.dp).clip(MaterialTheme.shapes.medium), 180)
                    }
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.titleMedium, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                        if (item.trackIds.isNotEmpty()) Text(songCount(item.trackIds.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    if (creating) {
        CreatePlaylistDialog(app, account, emptyList(), "") { created, name, _ ->
            creating = false
            if (created != null) selected = FfiMusicPlaylist(created, name, emptyList(), emptyList())
        }
    }
}

@Composable
private fun PlaylistTracks(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    playlist: FfiMusicPlaylist,
    revision: Int,
    canEditQueue: Boolean,
    play: (List<FfiTrack>, Int) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
    renamed: (String, String) -> Unit,
    deleted: () -> Unit,
) {
    var permissions by remember(account, playlist.id) { mutableStateOf<FfiPlaylistPermissions?>(null) }
    var edit by remember(account, playlist.id) { mutableStateOf(false) }
    var rename by remember(account, playlist.id) { mutableStateOf(false) }
    var confirmDelete by remember(account, playlist.id) { mutableStateOf(false) }
    var deleting by remember(account, playlist.id) { mutableStateOf(false) }
    var deleteFailed by remember(account, playlist.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, playlist.id, revision) {
        permissions = try {
            app.playlistPermissions(account, playlist.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            FfiPlaylistPermissions(editTracks = false, rename = false, reorder = false)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (permissions?.editTracks == true) {
            TextButton(onClick = { edit = !edit }) { Text(if (edit) uiText(R.string.ui_done_editing) else uiText(R.string.ui_edit_songs)) }
        }
        if (permissions?.rename == true && !edit) {
            TextButton(onClick = { rename = true }, enabled = !deleting) { Text(uiText(R.string.ui_rename)) }
            if (permissions?.editTracks == true) {
                TextButton(onClick = { confirmDelete = true }, enabled = !deleting) { Text(uiText(R.string.ui_delete_playlist)) }
            }
        }
    }
    if (deleteFailed) Notice(uiText(R.string.ui_delete_playlist_failed), error = true)
    if (confirmDelete) AlertDialog(
        onDismissRequest = { if (!deleting) confirmDelete = false },
        title = { Text(uiText(R.string.ui_delete_playlist_confirm)) },
        text = { Text(uiText(R.string.ui_playlist_delete_notice, playlist.name)) },
        confirmButton = {
            TextButton(enabled = !deleting, onClick = {
                deleting = true
                deleteFailed = false
                scope.launch {
                    try {
                        app.deletePlaylist(account, playlist.id)
                        confirmDelete = false
                        deleted()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        confirmDelete = false
                        deleteFailed = true
                    } finally {
                        deleting = false
                    }
                }
            }) { Text(uiText(R.string.ui_delete_playlist), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(enabled = !deleting, onClick = { confirmDelete = false }) { Text(uiText(R.string.ui_cancel)) } },
    )
    if (rename) {
        PlaylistNameDialog(uiText(R.string.ui_rename), playlist.name, onDismiss = { rename = false }) { name ->
            val id = app.renamePlaylist(account, playlist.id, name)
            rename = false
            renamed(id, name)
        }
    }
    if (edit && permissions?.editTracks == true) {
        EditableEntries(app, account, playlist.id, revision, permissions?.reorder == true)
    } else {
        key(playlist.id, revision) {
            CollectionPlayback(app, account, playlist.id, playlist = true, canEditQueue, play, enqueue,
                readEditableEntries = permissions?.editTracks == true)
        }
    }
}

@Composable
private fun EditableEntries(app: AudiofonyxApplication, account: SavedAudioAccount, id: String, revision: Int, canReorder: Boolean) {
    val scope = rememberCoroutineScope()
    var rows by remember(account, id) { mutableStateOf(emptyList<FfiPlaylistEntry>()) }
    var loading by remember(account, id) { mutableStateOf(true) }
    var changing by remember(account, id) { mutableStateOf(false) }
    var failure by remember(account, id) { mutableStateOf<String?>(null) }
    var retry by remember(account, id) { mutableIntStateOf(0) }
    LaunchedEffect(account, id, revision, retry) {
        loading = true
        try {
            if (retry > 0) check(app.playlistPermissions(account, id).editTracks)
            rows = app.editableRows(account, id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            rows = emptyList()
            failure = uiText(R.string.ui_playlist_edit_load_failed)
        } finally {
            loading = false
        }
    }
    var removal by remember(account, id, revision, retry) { mutableStateOf<Int?>(null) }
    var moving by remember(account, id, revision, retry) { mutableStateOf<Int?>(null) }
    fun change(index: Int, target: Int?) {
        if (changing || loading || (target != null && !canReorder)) return
        val expected = rows
        changing = true
        failure = null
        scope.launch {
            try {
                app.editPlaylistEntry(account, id, expected, index, target)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: PlaylistChanged) {
                failure = uiText(R.string.ui_playlist_edit_cancelled)
                loading = true
                retry++
            } catch (_: Exception) {
                failure = uiText(R.string.ui_playlist_change_unconfirmed)
                loading = true
                retry++
            } finally {
                changing = false
            }
        }
    }

    moving?.let { index ->
        val entry = rows.getOrNull(index) ?: return@let
        MovePositionDialog(entry.track.title, index, rows.size, !changing && !loading,
            dismiss = { moving = null }) { target -> change(index, target) }
    }

    removal?.let { index ->
        val entry = rows.getOrNull(index) ?: return@let
        AlertDialog(
            onDismissRequest = { removal = null },
            title = { Text(uiText(R.string.ui_playlist_remove_confirm)) },
            text = { Text(uiText(R.string.ui_playlist_remove_notice, entry.track.title, index + 1)) },
            confirmButton = {
                TextButton(onClick = { removal = null; change(index, null) }, enabled = !loading && !changing) {
                    Text(uiText(R.string.ui_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removal = null }) { Text(uiText(R.string.ui_cancel)) } },
        )
    }

    if (loading || changing) LinearProgressIndicator(Modifier.fillMaxWidth())
    failure?.let { message ->
        Notice(message, error = true)
        if (!loading) TextButton(onClick = { failure = null; retry++ }) { Text(uiText(R.string.ui_refresh_playlist)) }
    }
    if (!loading && rows.isEmpty() && failure == null) {
        Text(uiText(R.string.ui_playlist_add_help))
    }
    if (!canReorder && rows.size > 1) SettingHint(uiText(R.string.ui_playlist_reorder_help))
    val songs = remember(rows) { rows.map { it.track } }
    val matches = key(account, id) { PlaylistSearch(songs) }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        items(matches, key = { it }) { index ->
            val entry = rows[index]
            Column(Modifier.fillMaxWidth()) {
                Text("${index + 1} · ${entry.track.title}", style = MaterialTheme.typography.titleSmall)
                val detail = listOfNotNull(entry.track.artist, entry.track.album).joinToString(" · ")
                if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (canReorder) {
                    TextButton(
                        onClick = { change(index, index - 1) },
                        enabled = index > 0 && !changing && !loading,
                        modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_playlist_entry_up, entry.track.title, index + 1) },
                    ) { Text("↑", style = MaterialTheme.typography.titleLarge) }
                    TextButton(
                        onClick = { change(index, index + 1) },
                        enabled = index + 1 < rows.size && !changing && !loading,
                        modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_playlist_entry_down, entry.track.title, index + 1) },
                    ) { Text("↓", style = MaterialTheme.typography.titleLarge) }
                    TextButton(onClick = { moving = index },
                        enabled = rows.size > 1 && !changing && !loading) { Text(uiText(R.string.ui_move)) }
                    }
                    TextButton(onClick = { removal = index },
                        enabled = !changing && !loading) { Text(uiText(R.string.ui_remove)) }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
internal fun CreatePlaylistDialog(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    tracks: List<FfiTrack>,
    initialName: String,
    finished: (String?, String, Boolean) -> Unit,
) {
    var partial by remember { mutableStateOf<Pair<String, String>?>(null) }
    val incomplete = partial
    if (incomplete != null) {
        AlertDialog(
            onDismissRequest = { finished(incomplete.first, incomplete.second, false) },
            title = { Text(uiText(R.string.ui_playlist_created)) },
            text = { Text(uiText(R.string.ui_playlist_partial_save)) },
            confirmButton = { TextButton(onClick = { finished(incomplete.first, incomplete.second, false) }) { Text(uiText(R.string.ui_ok)) } },
        )
    } else {
        PlaylistNameDialog(
            title = if (tracks.isEmpty()) uiText(R.string.ui_new_playlist) else uiText(R.string.ui_save_as_playlist),
            initialName = initialName,
            onDismiss = { finished(null, "", false) },
        ) { name ->
            val created = app.createPlaylist(account, name, tracks)
            if (created.tracksSaved) finished(created.id, name, true)
            else partial = created.id to name
        }
    }
}

@Composable
private fun PlaylistNameDialog(title: String, initialName: String, onDismiss: () -> Unit, save: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember(initialName) { mutableStateOf(initialName) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text(uiText(R.string.ui_name)) }, singleLine = true, enabled = !busy)
                if (failed) Text(uiText(R.string.ui_playlist_save_failed),
                    color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(uiText(R.string.ui_cancel)) } },
        confirmButton = {
            TextButton(
                enabled = !busy && name.isNotBlank() && name.length <= 120 && name.none(Char::isISOControl),
                onClick = {
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            save(name.trim())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (busy) uiText(R.string.ui_saving) else uiText(R.string.ui_save)) }
        },
    )
}

@Composable
internal fun ChoosePlaylistDialog(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    track: FfiTrack,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var lists by remember(account) { mutableStateOf(emptyList<FfiMusicPlaylist>()) }
    var busy by remember(account) { mutableStateOf(true) }
    var failure by remember(account) { mutableStateOf(false) }
    var create by remember(account) { mutableStateOf(false) }
    LaunchedEffect(account) {
        try {
            lists = app.browsePlaylists(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        } finally {
            busy = false
        }
    }
    if (create) {
        CreatePlaylistDialog(app, account, listOf(track), "") { _, _, _ -> close() }
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(uiText(R.string.ui_add_to_playlist)) },
        text = {
            Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failure) Text(uiText(R.string.ui_playlist_action_failed),
                    color = MaterialTheme.colorScheme.error)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
                    items(lists, key = { it.id }) { item ->
                        TextButton(onClick = {
                            busy = true
                            failure = false
                            scope.launch {
                                try {
                                    check(app.playlistPermissions(account, item.id).rename)
                                    app.appendPlaylist(account, item.id, listOf(track))
                                    close()
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    failure = true
                                } finally {
                                    busy = false
                                }
                            }
                        }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(item.name) }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text(uiText(R.string.ui_close)) } },
        confirmButton = { TextButton(onClick = { create = true }, enabled = !busy) { Text(uiText(R.string.ui_new_playlist)) } },
    )
}


@Composable
internal fun MovePositionDialog(
    title: String, index: Int, count: Int, enabled: Boolean,
    dismiss: () -> Unit, move: (Int) -> Unit,
) {
    var input by remember(index) { mutableStateOf("") }
    val destination = input.toIntOrNull()?.takeIf { it in 1..count }
    AlertDialog(
        onDismissRequest = { dismiss() },
        title = { Text(uiText(R.string.ui_queue_move_to)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${index + 1} · ${title}", maxLines = 2, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = input,
                    onValueChange = { value -> if (value.all { it in '0'..'9' }) input = value },
                    label = { Text(uiText(R.string.ui_playlist_position_range, count)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = input.isNotEmpty() && destination == null,
                )
                Row {
                    TextButton(onClick = { input = "1" }) { Text(uiText(R.string.ui_start)) }
                    TextButton(onClick = { input = count.toString() }) { Text(uiText(R.string.ui_end)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = destination != null && destination != index + 1 && enabled,
                onClick = {
                    destination?.let { position ->
                        dismiss()
                        move(position - 1)
                    }
                },
            ) { Text(uiText(R.string.ui_move)) }
        },
        dismissButton = { TextButton(onClick = { dismiss() }) { Text(uiText(R.string.ui_cancel)) } },
    )
}

// Keep the original occurrence indices for playback, moves and removal.
@Composable
internal fun PlaylistSearch(tracks: List<FfiTrack>): List<Int> {
    var query by remember { mutableStateOf("") }
    val term = remember(query) { voiceKey(query) }
    val positions = if (term.isEmpty()) remember(tracks.size) { tracks.indices.toList() } else {
        val fields = remember(tracks) {
            tracks.map { voiceKey("${it.title} ${it.artist.orEmpty()} ${it.album.orEmpty()}") }
        }
        remember(fields, term) {
            val words = term.split(' ')
            fields.indices.filter { index -> words.all { it in fields[index] } }
        }
    }
    if (tracks.isNotEmpty() || query.isNotEmpty()) {
        OutlinedTextField(
            value = query, onValueChange = { query = it }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            label = { Text(uiText(R.string.ui_playlist_search)) },
            placeholder = { Text(uiText(R.string.ui_search_track_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = {
                if (query.isNotEmpty()) PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_clear_search)) { query = "" }
            },
        )
        val summary = when {
            positions.isEmpty() -> uiText(R.string.ui_no_matches)
            term.isNotEmpty() -> uiText(R.string.ui_playlist_original_positions, positions.size, tracks.size)
            else -> songCount(tracks.size)
        }
        Text(summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    return positions
}
