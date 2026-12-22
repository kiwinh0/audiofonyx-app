package org.audiofonyx.app

import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal class SearchSession {
    var query by mutableStateOf("")
    var submitted by mutableStateOf<String?>(null)
    var section by mutableStateOf(LibrarySection.Songs)
    var recent by mutableStateOf(emptyList<String>())

    fun submit(term: String) {
        query = term.trim()
        submitted = query
        recent = (listOf(query) + recent.filterNot { it.equals(query, ignoreCase = true) }).take(5)
    }
}

@Composable
private fun SearchField(session: SearchSession, busy: Boolean, offline: Boolean) {
    val focus = LocalFocusManager.current
    val enabled = !busy && session.query.isNotBlank()
    fun runSearch(term: String) {
        if (busy || term.isBlank()) return
        focus.clearFocus()
        session.submit(term)
    }
    val colors = MaterialTheme.colorScheme
    TextField(
        value = session.query,
        onValueChange = { if (it.length <= 512) session.query = it },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainer,
            focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
            unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
        ),
        singleLine = true,
        placeholder = { Text(if (offline) uiText(R.string.ui_browse_search_downloads) else uiText(R.string.ui_browse_search_title_artist), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { runSearch(session.query) }),
        trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (session.query.isNotEmpty()) PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_clear_search)) {
                    session.query = ""
                    session.submitted = null
                }
                FilledIconButton(enabled = enabled, onClick = { runSearch(session.query) }) {
                    Icon(painterResource(R.drawable.ic_search), uiText(R.string.ui_browse_search_music))
                }
            }
        },
    )
    if (busy || session.query.isNotBlank()) return
    if (session.recent.isEmpty()) {
        EmptyState(R.drawable.ic_search, uiText(R.string.ui_browse_find_music),
            if (offline) uiText(R.string.ui_browse_find_downloads_hint) else uiText(R.string.ui_browse_find_music_hint))
        return
    }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(uiText(R.string.ui_browse_recent_searches), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { session.recent = emptyList() }) { Text(uiText(R.string.ui_browse_clear_all)) }
    }
    session.recent.forEach { term ->
        Surface(onClick = { runSearch(term) }, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(shape = CircleShape, color = colors.secondaryContainer) {
                    Icon(painterResource(R.drawable.ic_car_recent), null, Modifier.padding(8.dp).size(18.dp))
                }
                Text(term, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_browse_forget_term, term)) { session.recent = session.recent - term }
            }
        }
    }
}

private val searchSections = listOf(LibrarySection.Songs, LibrarySection.Artists, LibrarySection.Albums)

@Composable
internal fun LibrarySearch(
    app: AudiofonyxApplication, account: SavedAudioAccount, connection: AudioConnectionState,
    session: SearchSession, canEdit: Boolean, play: (FfiTrack) -> Unit,
    playCollection: (List<FfiTrack>, Int) -> Unit, enqueue: (FfiTrack, Boolean) -> Unit,
) {
    val term = session.submitted
    val section = session.section
    val library = connection.selectedLibraryId
    var detail by remember(session, term, section) { mutableStateOf<FfiMusicEntry?>(null) }
    val selected = detail
    val scroll = key(session, term, section) { rememberLazyListState() }
    val covers = remember(account) { LruCache<String, ImageBitmap>(24) }
    val collections = remember(session, term, section, connection.libraryRevision) { CollectionPager() }

    if (selected != null) {
        if (section == LibrarySection.Artists) {
            ArtistBrowser(app, account, library, canEdit, playCollection, enqueue, connection.libraryRevision, selected) { detail = null }
        } else {
            AlbumBrowser(app, account, library, canEdit, playCollection, enqueue, selected, uiText(R.string.ui_browse_back_results)) { detail = null }
        }
        return
    }

    SearchField(session, connection.busy, connection.offlineOnly)
    if (term == null || term != session.query.trim() || connection.busy) return
    SectionFilters(searchSections, section, true) { session.section = it }
    if (connection.offlineOnly) {
        DownloadedBrowser(app, account, section, term, canEdit, playCollection, enqueue)
        return
    }

    key(session, term, section, connection.libraryRevision) {
        if (section == LibrarySection.Songs) {
            PagedCatalog<FfiTrack>(
                load = { offset ->
                    val page = app.searchTracks(account, term, offset, 60u)
                    page.tracks to page.next
                },
                emptyMessage = uiText(R.string.ui_browse_track_no_match),
            ) { tracks, more -> TrackPage(tracks, more, canEdit, play, enqueue) }
        } else {
            val artist = section == LibrarySection.Artists
            val kind = if (artist) FfiMusicCollection.ARTIST else FfiMusicCollection.ALBUM
            CollectionPages(
                pager = collections,
                load = { start -> app.searchCollections(account, kind, term, start, 60u) },
                emptyMessage = uiText(R.string.ui_browse_other_search_name),
            ) { entries, more ->
                CollectionResults(app, account, entries, artist, scroll, covers, more = more) { detail = it }
            }
        }
    }
}

@Composable
private fun CollectionResults(
    app: AudiofonyxApplication, account: SavedAudioAccount, entries: List<FfiMusicEntry>,
    artist: Boolean, scroll: LazyListState, covers: LruCache<String, ImageBitmap>,
    local: DownloadedLibrary? = null, more: (() -> Unit)? = null, select: (FfiMusicEntry) -> Unit,
) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), state = scroll,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(entries, key = { it.id }) { entry ->
            Surface(onClick = { select(entry) }, shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    AlbumCover(app, account, entry.id, covers,
                        Modifier.size(60.dp).clip(if (artist) CircleShape else MaterialTheme.shapes.medium),
                        if (artist) CarArtKind.Artist else CarArtKind.Album, maxPixels = 240,
                        artistName = entry.name.takeIf { artist })
                    Column(Modifier.weight(1f)) {
                        Text(entry.name, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (local != null) {
                            val label = local.groupDetail(artist, entry.id)
                            Text(label, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        if (more != null) item {
            OutlinedButton(onClick = more, modifier = Modifier.fillMaxWidth()) {
                Text(if (artist) uiText(R.string.ui_browse_more_artists) else uiText(R.string.ui_browse_more_albums))
            }
        }
    }
}

private data class DownloadedResults(
    val library: DownloadedLibrary,
    val entries: List<FfiMusicEntry> = emptyList(),
    val songs: List<FfiTrack> = emptyList(),
)

@Composable
internal fun DownloadedBrowser(
    app: AudiofonyxApplication, account: SavedAudioAccount, section: LibrarySection,
    term: String, canEdit: Boolean, play: (List<FfiTrack>, Int) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
) = key(account, section, term) {
    val revision by app.downloads.storageRevision.collectAsState()
    val artist = section == LibrarySection.Artists
    val covers = remember { LruCache<String, ImageBitmap>(24) }
    val scroll = rememberLazyListState()
    var selected by remember { mutableStateOf<FfiMusicEntry?>(null) }
    var release by remember(selected) { mutableStateOf<FfiMusicEntry?>(null) }
    val artistScroll = key(selected) { rememberLazyListState() }
    val albumScroll = key(release) { rememberLazyListState() }
    val releasesScroll = key(selected) { rememberLazyListState() }
    fun back() {
        if (release != null) release = null else selected = null
    }
    var retry by remember { mutableIntStateOf(0) }
    var result by remember(revision, retry) { mutableStateOf<DownloadedResults?>(null) }
    var failed by remember(revision, retry) { mutableStateOf(false) }
    LaunchedEffect(revision, retry) {
        try {
            result = withContext(Dispatchers.IO) {
                val library = app.downloadedIndex.load(account)
                if (section == LibrarySection.Songs) DownloadedResults(library, songs = library.matchingSongs(term))
                else DownloadedResults(library, entries = library.matchingGroups(artist, term))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    BackHandler(selected != null) { back() }
    val data = result
    val entry = release ?: selected
    val showingArtist = artist && release == null
    if (entry != null) {
        TextButton(onClick = { back() }) {
            Text(if (release != null) uiText(R.string.ui_browse_back_artist) else if (term.isBlank()) uiText(R.string.ui_browse_back_section, section.label.lowercase(AppUiText.locale())) else uiText(R.string.ui_browse_back_results))
        }
    } else SectionHeading(uiText(R.string.ui_download_available))
    when {
        failed -> {
            Notice(uiText(R.string.ui_browse_downloads_read_failed), error = true)
            OutlinedButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry)) }
        }
        data == null -> Notice(uiText(R.string.ui_browse_reading_downloads), busy = true)
        data.library.tracks.isEmpty() -> EmptyState(R.drawable.ic_car_download, uiText(R.string.ui_browse_no_downloads),
            uiText(R.string.ui_browse_downloads_empty_help))
        entry == null && section != LibrarySection.Songs && data.entries.isNotEmpty() ->
            CollectionResults(app, account, data.entries, artist, scroll, covers, data.library) { selected = it }
        else -> {
            val tracks = when {
                entry == null -> data.songs
                showingArtist -> data.library.artistSongs(entry.id)
                else -> data.library.albumSongs(entry.id)
            }
            val songList = if (release == null) artistScroll else albumScroll
            if (entry != null && !showingArtist) DiscNavigation(tracks, songList, headerItems = 1)
            if (tracks.isEmpty()) {
                EmptyState(section.icon, uiText(R.string.ui_no_matches), uiText(R.string.ui_browse_downloads_try_other))
            } else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp),
                state = songList) {
                if (entry != null) item {
                    CollectionHeader(uiText(R.string.ui_browse_offline_upper), entry.name, artwork = { modifier ->
                        AlbumCover(app, account, entry.id, covers, modifier,
                            if (showingArtist) CarArtKind.Artist else CarArtKind.Album, artistName = entry.name.takeIf { showingArtist })
                    }, artworkShape = if (showingArtist) CircleShape else MaterialTheme.shapes.large) {
                        Text(data.library.groupDetail(showingArtist, entry.id), color = Mint,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        FilledTonalButton(onClick = { play(tracks, 0) }, enabled = canEdit) { Text(uiText(R.string.ui_play)) }
                    }
                }
                if (entry != null && showingArtist) {
                    val albums = data.library.artistAlbums(entry.id)
                    if (albums.isNotEmpty()) item {
                        SectionHeading(uiText(R.string.ui_browse_downloaded_albums))
                        LazyRow(state = releasesScroll, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(albums, key = { it.id }) { album ->
                                Surface(onClick = { release = album }, shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surfaceContainer) {
                                    Column(Modifier.width(136.dp).padding(8.dp)) {
                                        val songs = data.library.albumSongs(album.id)
                                        ReleaseCover(app, account, album.id, covers, songs.firstNotNullOfOrNull { it.year })
                                        Text(album.name, Modifier.padding(top = 6.dp),
                                            style = MaterialTheme.typography.titleSmall, maxLines = 2,
                                            overflow = TextOverflow.Ellipsis)
                                        Text(songCount(songs.size),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        SectionHeading(uiText(R.string.ui_songs))
                    }
                }
                itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                    TrackActions(track, canEdit, { play(tracks, index) }, enqueue, albumOrder = entry != null && !showingArtist)
                }
            }
        }
    }
}
