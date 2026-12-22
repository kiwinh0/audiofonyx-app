package org.audiofonyx.app

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.audiofonyx.core.FfiAudiofonyxLibraryFacets
import org.audiofonyx.core.FfiAudiofonyxMusicOrder
import org.audiofonyx.core.FfiTrack

internal data class NativeMusicFilter(
    val genre: String? = null,
    val year: String? = null,
    val order: FfiAudiofonyxMusicOrder = FfiAudiofonyxMusicOrder.LIBRARY,
) {
    val isDefault: Boolean
        get() = genre == null && year == null && order == FfiAudiofonyxMusicOrder.LIBRARY
}

@StringRes
private fun FfiAudiofonyxMusicOrder.label(): Int = when (this) {
    FfiAudiofonyxMusicOrder.LIBRARY -> R.string.browse_sort_library
    FfiAudiofonyxMusicOrder.TITLE -> R.string.browse_sort_title
    FfiAudiofonyxMusicOrder.YEAR -> R.string.browse_sort_year
    FfiAudiofonyxMusicOrder.MOST_TRACKS -> R.string.browse_sort_track_count
    FfiAudiofonyxMusicOrder.RECENTLY_ADDED -> R.string.browse_sort_recent
    FfiAudiofonyxMusicOrder.DURATION -> R.string.browse_sort_duration
}

private enum class FacetPicker { Genre, Year, Order }

@Composable
internal fun NativeMusicFilters(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    albums: Boolean,
    filter: NativeMusicFilter,
    change: (NativeMusicFilter) -> Unit,
) {
    val libraryRevision = app.state().libraryRevision
    var facets by remember(account, libraryRevision) { mutableStateOf<FfiAudiofonyxLibraryFacets?>(null) }
    var picker by remember(account) { mutableStateOf<FacetPicker?>(null) }
    LaunchedEffect(account, libraryRevision) {
        try {
            facets = app.nativeMusicFacets(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Older servers and restricted sessions keep the ordinary library.
        }
    }

    val available = facets ?: return
    val hasFilters = available.genres.isNotEmpty() || available.years.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (available.genres.isNotEmpty()) FilterChip(
                selected = filter.genre != null,
                onClick = { picker = FacetPicker.Genre },
                label = { Text(filter.genre ?: stringResource(R.string.browse_genre), maxLines = 1) },
                modifier = Modifier.weight(1f, fill = false),
            )
            if (available.years.isNotEmpty()) FilterChip(
                selected = filter.year != null,
                onClick = { picker = FacetPicker.Year },
                label = { Text(filter.year ?: stringResource(R.string.browse_year), maxLines = 1) },
                modifier = Modifier.weight(1f, fill = false),
            )
            FilterChip(
                selected = filter.order != FfiAudiofonyxMusicOrder.LIBRARY,
                onClick = { picker = FacetPicker.Order },
                label = { Text(stringResource(if (filter.order == FfiAudiofonyxMusicOrder.LIBRARY) R.string.browse_sort else filter.order.label()), maxLines = 1) },
                modifier = Modifier.weight(if (hasFilters) 1.3f else 1f, fill = false),
            )
        }
        if (!filter.isDefault) TextButton(onClick = { change(NativeMusicFilter()) }) {
            Text(stringResource(R.string.browse_reset))
        }
    }

    when (picker) {
        FacetPicker.Genre -> FacetDialog(
            stringResource(R.string.browse_genre), available.genres.distinctBy { it.lowercase() },
            filter.genre, stringResource(R.string.browse_any_genre), { picker = null },
        ) { value -> change(filter.copy(genre = value)); picker = null }
        FacetPicker.Year -> FacetDialog(
            stringResource(R.string.browse_year), available.years.distinct(),
            filter.year, stringResource(R.string.browse_any_year), { picker = null },
        ) { value -> change(filter.copy(year = value)); picker = null }
        FacetPicker.Order -> {
            val options = listOf(FfiAudiofonyxMusicOrder.LIBRARY, FfiAudiofonyxMusicOrder.TITLE, FfiAudiofonyxMusicOrder.YEAR) +
                if (albums) listOf(FfiAudiofonyxMusicOrder.MOST_TRACKS)
                else listOf(FfiAudiofonyxMusicOrder.RECENTLY_ADDED, FfiAudiofonyxMusicOrder.DURATION)
            AlertDialog(
                onDismissRequest = { picker = null },
                title = { Text(stringResource(R.string.browse_sort)) },
                text = {
                    Column {
                        options.forEach { option ->
                            FilterOption(stringResource(option.label()), filter.order == option) {
                                change(filter.copy(order = option))
                                picker = null
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { picker = null }) { Text(stringResource(R.string.browse_close)) } },
            )
        }
        null -> Unit
    }
}

@Composable
private fun FacetDialog(
    title: String, choices: List<String>, selected: String?, anyLabel: String,
    dismiss: () -> Unit, pick: (String?) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val shown = remember(choices, query) { choices.filter { it.contains(query.trim(), ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = {
            Column {
                if (choices.size > 12) OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.browse_find_filter)) },
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                    item { FilterOption(anyLabel, selected == null) { pick(null) } }
                    items(shown, key = { it }) { choice -> FilterOption(choice, selected.equals(choice, true)) { pick(choice) } }
                    if (shown.isEmpty()) item {
                        Text(stringResource(R.string.browse_no_filters), Modifier.padding(vertical = 8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.browse_close)) } },
    )
}

@Composable
private fun FilterOption(label: String, selected: Boolean, choose: () -> Unit) {
    TextButton(onClick = choose, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(end = 10.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun NativeSongs(
    app: AudiofonyxApplication, account: SavedAudioAccount, libraryId: String,
    canEditQueue: Boolean, play: (FfiTrack) -> Unit, enqueue: (FfiTrack, Boolean) -> Unit,
) {
    var genre by rememberSaveable(account.credentialReference) { mutableStateOf<String?>(null) }
    var year by rememberSaveable(account.credentialReference) { mutableStateOf<String?>(null) }
    var order by rememberSaveable(account.credentialReference) { mutableStateOf(FfiAudiofonyxMusicOrder.LIBRARY) }
    val filter = NativeMusicFilter(genre, year, order)
    NativeMusicFilters(app, account, albums = false, filter) { genre = it.genre; year = it.year; order = it.order }
    key(account, libraryId, filter) {
        PagedCatalog(
            load = { app.browseLibraryTracks(account, libraryId, it, 60u, filter) },
            emptyMessage = stringResource(if (filter.isDefault) R.string.browse_no_songs else R.string.browse_no_filtered_songs),
        ) { tracks, more -> TrackPage(tracks, more, canEditQueue, play, enqueue) }
    }
}

@Composable
internal fun NativeAlbumSongs(
    app: AudiofonyxApplication, account: SavedAudioAccount, albumId: String,
    canEditQueue: Boolean, play: (List<FfiTrack>, Int) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
    onTitle: (String) -> Unit,
    onArtist: @Composable (org.audiofonyx.core.FfiMusicEntry) -> Unit,
) {
    var detail by remember(account, albumId) { mutableStateOf<org.audiofonyx.core.FfiAudiofonyxAlbumDetail?>(null) }
    var error by remember(account, albumId) { mutableStateOf(false) }
    var revision by remember(account, albumId) { mutableIntStateOf(0) }
    LaunchedEffect(account, albumId, revision) {
        error = false
        try {
            detail = app.nativeAlbumDetail(account, albumId).also { onTitle(it.album.title) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    val album = detail
    if (error) {
        Notice(stringResource(R.string.browse_detail_error), error = true)
        TextButton(onClick = { revision++ }) { Text(stringResource(R.string.browse_retry)) }
        return
    }
    if (album == null) {
        Notice(stringResource(R.string.browse_detail_loading), busy = true)
        return
    }
    if (album.album.artistId.isNotBlank() && album.album.artist.isNotBlank()) {
        onArtist(org.audiofonyx.core.FfiMusicEntry(album.album.artistId, album.album.artist))
    }
    val tracks = remember(album) { album.tracks.sortedWith(albumOrder) }
    val detailText = listOfNotNull(
        album.album.year.takeIf(String::isNotBlank),
        stringResource(R.string.browse_track_count, album.album.trackCount.toInt()),
        stringResource(R.string.browse_compilation).takeIf { album.album.isCompilation },
    ).joinToString(" · ")
    Text(detailText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (tracks.isEmpty()) {
        Notice(stringResource(R.string.browse_no_songs))
        return
    }
    Button(onClick = { play(tracks, 0) }, enabled = canEditQueue, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.browse_play_album))
    }
    val list = key(account, albumId) { rememberLazyListState() }
    DiscNavigation(tracks, list)
    LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        items(tracks.size, key = { tracks[it].id }) { index ->
            TrackActions(tracks[index], canEditQueue, { play(tracks, index) }, enqueue, albumOrder = true)
        }
    }
}
