package org.audiofonyx.app

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import org.audiofonyx.core.FfiAudiofonyxAlbumDetail
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiMusicEntry
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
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

private enum class FacetPicker { Genre, Year }

@Composable
internal fun NativeMusicFilters(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    albums: Boolean,
    filter: NativeMusicFilter,
    trailing: @Composable RowScope.() -> Unit = {},
    change: (NativeMusicFilter) -> Unit,
) {
    val libraryRevision = app.state().libraryRevision
    var facets by remember(account, libraryRevision) { mutableStateOf<FfiAudiofonyxLibraryFacets?>(null) }
    var open by remember(account) { mutableStateOf(false) }
    LaunchedEffect(account, libraryRevision) {
        try {
            facets = app.nativeMusicFacets(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Older servers and restricted sessions keep the ordinary library.
        }
    }

    val available = facets
    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (available != null) FilledTonalButton(onClick = { open = true }, modifier = Modifier.weight(2.4f, fill = false)) {
            Icon(painterResource(R.drawable.ic_tune), null, Modifier.size(20.dp),
                tint = if (filter.isDefault) LocalContentColor.current else MaterialTheme.colorScheme.primary)
            val active = listOfNotNull(filter.genre, filter.year,
                stringResource(filter.order.label()).takeIf { filter.order != FfiAudiofonyxMusicOrder.LIBRARY })
            Text(active.joinToString(" · ").ifEmpty { stringResource(R.string.browse_filter_sort) },
                Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
    if (open && available != null) FilterSheet(available, albums, filter, { open = false }) { open = false; change(it) }
}

/** Genre, year and order in one place, applied together. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    available: FfiAudiofonyxLibraryFacets, albums: Boolean, filter: NativeMusicFilter,
    dismiss: () -> Unit, apply: (NativeMusicFilter) -> Unit,
) {
    var draft by remember(filter) { mutableStateOf(filter) }
    var picker by remember { mutableStateOf<FacetPicker?>(null) }
    ModalBottomSheet(onDismissRequest = dismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, shape = SheetShape,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = PageMargin).padding(bottom = 16.dp)) {
            Text(stringResource(R.string.browse_filter_sort), style = MaterialTheme.typography.titleLarge)
            RowGroup {
                if (available.genres.isNotEmpty()) MenuRow(R.drawable.ic_car_music, stringResource(R.string.browse_genre),
                    draft.genre ?: stringResource(R.string.browse_any_genre)) { picker = FacetPicker.Genre }
                if (available.years.isNotEmpty()) MenuRow(R.drawable.ic_car_recent, stringResource(R.string.browse_year),
                    draft.year ?: stringResource(R.string.browse_any_year)) { picker = FacetPicker.Year }
            }
            PageHeading(stringResource(R.string.browse_sort))
            val options = listOf(FfiAudiofonyxMusicOrder.LIBRARY, FfiAudiofonyxMusicOrder.TITLE, FfiAudiofonyxMusicOrder.YEAR) +
                if (albums) listOf(FfiAudiofonyxMusicOrder.MOST_TRACKS)
                else listOf(FfiAudiofonyxMusicOrder.RECENTLY_ADDED, FfiAudiofonyxMusicOrder.DURATION)
            RowGroup(Modifier.selectableGroup()) {
                options.forEach { option ->
                    Row(Modifier.groupedRow().selectable(draft.order == option, role = Role.RadioButton) { draft = draft.copy(order = option) }
                        .heightIn(min = 52.dp).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(option.label()), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        RadioButton(selected = draft.order == option, onClick = null)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { draft = NativeMusicFilter() }, enabled = !draft.isDefault) { Text(stringResource(R.string.browse_reset)) }
                Button(onClick = { apply(draft) }) { Text(stringResource(R.string.browse_apply)) }
            }
        }
    }
    when (picker) {
        FacetPicker.Genre -> FacetDialog(
            stringResource(R.string.browse_genre), available.genres.distinctBy { it.lowercase() },
            draft.genre, stringResource(R.string.browse_any_genre), { picker = null },
        ) { value -> draft = draft.copy(genre = value); picker = null }
        FacetPicker.Year -> FacetDialog(
            stringResource(R.string.browse_year), available.years.distinct(),
            draft.year, stringResource(R.string.browse_any_year), { picker = null },
        ) { value -> draft = draft.copy(year = value); picker = null }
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

/** A record: its cover from edge to edge, what can be done with it and its songs in order. */
@Composable
internal fun NativeAlbumPage(
    app: AudiofonyxApplication, account: SavedAudioAccount, album: FfiMusicEntry, covers: LruCache<String, ImageBitmap>,
    canEditQueue: Boolean, play: (List<FfiTrack>, Int) -> Unit, enqueue: (FfiTrack, Boolean) -> Unit,
    openArtist: (FfiMusicEntry) -> Unit,
) {
    var detail by remember(account, album.id) { mutableStateOf<FfiAudiofonyxAlbumDetail?>(null) }
    var error by remember(account, album.id) { mutableStateOf(false) }
    var revision by remember(account, album.id) { mutableIntStateOf(0) }
    LaunchedEffect(account, album.id, revision) {
        error = false
        try {
            detail = app.nativeAlbumDetail(account, album.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = true
        }
    }
    val loaded = detail
    val tracks = remember(loaded) { loaded?.tracks.orEmpty().sortedWith(albumOrder) }
    val info = loaded?.album
    val length = tracks.takeIf { list -> list.isNotEmpty() && list.all { it.playableSeconds() != null } }
        ?.sumOf { it.playableSeconds() ?: 0.0 }
    val subtitle = if (info == null) null else listOfNotNull(
        info.year.takeIf(String::isNotBlank),
        songCount(info.trackCount.toInt()),
        length?.let { playbackTime((it * 1000).toLong()) },
        stringResource(R.string.browse_compilation).takeIf { info.isCompilation },
    ).joinToString(" · ")
    val favorite = rememberCollectionFavorite(app, account, FfiMusicCollection.ALBUM, album.id)
    CoverPage(
        title = info?.title ?: album.name.ifBlank { stringResource(R.string.browse_album_category) }, subtitle = subtitle,
        link = info?.artist?.takeIf(String::isNotBlank)?.let { name ->
            name to { if (info.artistId.isNotBlank()) openArtist(FfiMusicEntry(info.artistId, name)) }
        },
        cover = { AlbumCover(app, account, album.id, covers, it, maxPixels = 800) },
        play = if (tracks.isEmpty()) null else ({
            RoundPlay(58.dp, canEditQueue, stringResource(R.string.browse_play_album)) { play(tracks, 0) }
        }),
    ) {
        val downloadLabel = stringResource(R.string.browse_download_album)
        ConnectedActions {
            ConnectedAction(R.drawable.ic_shuffle, stringResource(R.string.browse_shuffle), 0, 3,
                enabled = canEditQueue && tracks.isNotEmpty(), named = true) { play(tracks.shuffled(), 0) }
            CollectionDownloadAction(app, account, "album:${album.id}", downloadLabel, 1, 3) { start, limit ->
                app.downloadCollectionPage(account, album.id, playlist = false, start, limit)
            }
            FavoriteAction(favorite, 2, 3)
        }
        FavoriteProblem(favorite)
        CollectionDownloadStatus(app, account, "album:${album.id}", downloadLabel)
        when {
            error -> {
                Notice(stringResource(R.string.browse_detail_error), error = true)
                TextButton(onClick = { revision++ }) { Text(stringResource(R.string.browse_retry)) }
            }
            loaded == null -> Notice(stringResource(R.string.browse_detail_loading), busy = true)
            tracks.isEmpty() -> Notice(stringResource(R.string.browse_no_songs))
            else -> {
                val list = key(account, album.id) { rememberLazyListState() }
                DiscNavigation(tracks, list)
                LazyColumn(state = list, modifier = Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current)) {
                    items(tracks.size, key = { tracks[it].id }) { index ->
                        TrackActions(tracks[index], canEditQueue, { play(tracks, index) }, enqueue, albumOrder = true,
                            albumArtist = info?.artist)
                    }
                }
            }
        }
    }
}
