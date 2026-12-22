package org.audiofonyx.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilledTonalButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import org.audiofonyx.app.playback.voiceKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.audiofonyx.app.playback.owns
import org.audiofonyx.core.FfiTrack

@Composable
internal fun QueuePanel(
    state: PlaybackUiState,
    app: AudiofonyxApplication,
    account: SavedAudioAccount?,
    onBack: () -> Unit,
    onAction: (Int, QueueAction) -> Unit,
) {
    var saving by remember(account) { mutableStateOf<List<FfiTrack>?>(null) }
    var savedMessage by remember(account) { mutableStateOf<String?>(null) }
    var saveFailed by remember(account) { mutableStateOf(false) }
    var clearing by remember(account, state.queueRevision) { mutableStateOf<Int?>(null) }
    var moving by remember(account, state.queueRevision) { mutableStateOf<Int?>(null) }
    val next by app.upcoming.collectAsState()
    val upcoming = state.upcomingIndex(next)
    val act: (QueueAction) -> Unit = { onAction(state.queueRevision, it) }

    val list = key(account) { rememberLazyListState(initialFirstVisibleItemIndex = state.currentIndex?.coerceAtLeast(0) ?: 0) }
    var searching by remember(account, state.queue.isEmpty()) { mutableStateOf(false) }
    var query by remember(searching) { mutableStateOf("") }
    val term = remember(query) { voiceKey(query) }
    val results = if (term.isEmpty()) null else {
        val fields = remember(state.queue) { state.queue.map { voiceKey("${it.title} ${it.details}") } }
        remember(fields, term) {
            val words = term.split(' ')
            fields.indices.filter { index -> words.all { word -> word in fields[index] } }
        }
    }
    val hasEpisodes = remember(state.queue) { state.queue.any { it.episode } }
    val summary = remember(state.queue, results) {
        val count = results?.size ?: state.queue.size
        val label = when {
            results != null -> uiText(R.string.ui_count_of, count, state.queue.size)
            !hasEpisodes -> songCount(count)
            count == 1 -> "1 episodio"
            else -> uiText(R.string.ui_track_count, count)
        }
        var duration = 0L
        var partial = false
        repeat(count) { row ->
            val length = state.queue[results?.get(row) ?: row].durationMs
            if (length == null || Long.MAX_VALUE - duration < length) partial = true
            else duration += length
        }
        when {
            duration == 0L -> label
            partial -> "$label · ≥ ${playbackTime(duration)}"
            else -> "$label · ${playbackTime(duration)}"
        }
    }
    val visibleList = if (results == null) list else key(term) { rememberLazyListState() }
    BackHandler(searching) { searching = false }
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    val colors = MaterialTheme.colorScheme
    val largeText = androidx.compose.ui.platform.LocalDensity.current.fontScale >= 1.3f
    Column(Modifier.widthIn(max = 680.dp).fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayerAction(R.drawable.ic_collapse, if (searching) uiText(R.string.ui_queue_close_search) else uiText(R.string.ui_back_to_player)) {
                if (searching) searching = false else onBack()
            }
            Column(Modifier.weight(1f)) {
                Text(uiText(R.string.ui_queue), style = MaterialTheme.typography.headlineSmall)
                if (state.queue.isNotEmpty()) Text(summary,
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (state.queue.isNotEmpty()) {
                PlayerAction(R.drawable.ic_search, if (searching) uiText(R.string.ui_queue_close_search) else uiText(R.string.ui_queue_search), active = searching) {
                    searching = !searching
                }
            }
            state.currentIndex?.takeIf { !searching && it in state.queue.indices }?.let { index ->
                PlayerAction(R.drawable.ic_current_track, uiText(R.string.ui_jump_current_track, index + 1)) {
                    scope.launch { list.revealItem(index, reduced) }
                }
            }
        }
        if (state.queue.isEmpty()) {
            EmptyState(R.drawable.ic_car_music, uiText(R.string.ui_queue_empty), uiText(R.string.ui_queue_empty_help))
        } else if (searching) {
            val focus = remember { FocusRequester() }
            OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text(uiText(R.string.ui_search_track_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = {
                    if (query.isNotEmpty()) PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_clear_search)) { query = "" }
                },
                modifier = Modifier.fillMaxWidth().focusRequester(focus))
            LaunchedEffect(focus) { focus.requestFocus() }
            if (results?.isEmpty() == true) Notice(uiText(R.string.ui_queue_no_matches))
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!hasEpisodes && account != null && app.canManagePlaylists(account)) {
                    FilledTonalButton(onClick = {
                        val tracks = state.queue.mapNotNull { item ->
                            app.trackForMediaId(item.mediaId)?.takeIf(account::owns)
                        }
                        savedMessage = null
                        saveFailed = tracks.size != state.queue.size
                        if (!saveFailed) saving = tracks
                    }) { Text(uiText(R.string.ui_save_as_playlist)) }
                }
                if (state.canEditQueue) {
                    QueueOptions(uiText(R.string.ui_queue_options)) { dismiss ->
                        if (upcoming != null) {
                            DropdownMenuItem(text = { Text(uiText(R.string.ui_jump_next_track, upcoming + 1)) }, onClick = {
                                dismiss()
                                scope.launch { list.revealItem(upcoming, reduced) }
                            })
                        }
                        if (state.currentIndex != null && state.queue.size > 1) {
                            DropdownMenuItem(text = { Text(uiText(R.string.ui_queue_keep_current)) }, onClick = {
                                dismiss()
                                act(QueueAction.KeepCurrent)
                            })
                        }
                        DropdownMenuItem(text = { Text(uiText(R.string.ui_queue_clear)) }, onClick = {
                            dismiss()
                            clearing = state.queueRevision
                        })
                    }
                }
            }
            if (state.shuffle && state.queue.size > 1) {
                Text(uiText(R.string.ui_queue_shuffle_hint),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        savedMessage?.let { Text(it, Modifier.padding(bottom = 8.dp)) }
        if (saveFailed) {
            Text(uiText(R.string.ui_queue_unidentified),
                color = MaterialTheme.colorScheme.error)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), state = visibleList,
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(count = results?.size ?: state.queue.size, key = { results?.get(it) ?: it }) { row ->
                val index = results?.get(row) ?: row
                val item = state.queue[index]
                val current = index == state.currentIndex
                val tint by androidx.compose.animation.animateColorAsState(
                    if (current) colors.primaryContainer else Color.Transparent, motion(180), label = uiText(R.string.ui_current_track))
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(tint)
                    .semantics { selected = current }, verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(onClickLabel = uiText(R.string.ui_play)) { act(QueueAction.Play(index)) }
                        .padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val track = app.trackForMediaId(item.mediaId)
                        if (account != null && track != null && account.owns(track)) TrackThumbnail(app, account, track)
                        else Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge)
                        Column(Modifier.weight(1f)) {
                            if (current) Text(uiText(R.string.ui_now_playing_index, index + 1), style = MaterialTheme.typography.labelSmall,
                                color = colors.onPrimaryContainer)
                            if (!current && index == upcoming) Text(uiText(R.string.ui_up_next_index, index + 1),
                                style = MaterialTheme.typography.labelSmall, color = colors.primary)
                            Text(item.title, style = MaterialTheme.typography.titleMedium,
                                color = if (current) colors.onPrimaryContainer else colors.onSurface,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val details = if (largeText && item.durationMs != null)
                                listOf(item.details, playbackTime(item.durationMs)).filter(String::isNotBlank).joinToString(" · ")
                            else item.details
                            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall,
                                color = if (current) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                maxLines = if (largeText) 2 else 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (!largeText) item.durationMs?.let { duration ->
                        Text(playbackTime(duration), style = MaterialTheme.typography.labelSmall,
                            color = if (current) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.padding(end = 4.dp))
                    }
                    if (state.canEditQueue) {
                        key(state.queueRevision, index) {
                            QueueOptions(uiText(R.string.ui_queue_item_options, item.title, index + 1)) { dismiss ->
                                if (state.queue.size > 1) {
                                    DropdownMenuItem(text = { Text(uiText(R.string.ui_queue_move_to)) }, onClick = {
                                        dismiss()
                                        moving = index
                                    })
                                }
                                if (results == null && index > 0) {
                                    DropdownMenuItem(text = { Text(uiText(R.string.ui_move_up)) }, onClick = {
                                        dismiss()
                                        act(QueueAction.Move(index, index - 1))
                                    })
                                }
                                if (results == null && index < state.queue.lastIndex) {
                                    DropdownMenuItem(text = { Text(uiText(R.string.ui_move_down)) }, onClick = {
                                        dismiss()
                                        act(QueueAction.Move(index, index + 1))
                                    })
                                }
                                DropdownMenuItem(text = { Text(uiText(R.string.ui_queue_remove)) }, onClick = {
                                    dismiss()
                                    act(QueueAction.Remove(index))
                                })
                            }
                        }
                    }
                }
            }
        }
    }

    moving?.let { index ->
        val item = state.queue.getOrNull(index) ?: return@let
        MovePositionDialog(item.title, index, state.queue.size, state.canEditQueue,
            dismiss = { moving = null }) { target ->
            act(QueueAction.Move(index, target))
            if (!searching) scope.launch { list.revealItem(target, reduced) }
        }
    }
    val snapshot = saving
    if (account != null && snapshot != null) {
        CreatePlaylistDialog(app, account, snapshot, uiText(R.string.ui_playback_queue)) { id, name, complete ->
            saving = null
            if (id != null && complete) savedMessage = uiText(R.string.ui_saved_playlist_notice, name)
        }
    }
    clearing?.let { revision ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            title = { Text(uiText(R.string.ui_clear_queue_confirm)) },
            text = { Text(uiText(R.string.ui_playback_will_stop)) },
            confirmButton = {
                TextButton(onClick = {
                    clearing = null
                    onAction(revision, QueueAction.Clear)
                }) { Text(uiText(R.string.ui_queue_clear)) }
            },
            dismissButton = { TextButton(onClick = { clearing = null }) { Text(uiText(R.string.ui_cancel)) } },
        )
    }
}

@Composable
private fun QueueOptions(description: String, content: @Composable (() -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        PlayerAction(R.drawable.ic_more, description) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            content { open = false }
        }
    }
}
