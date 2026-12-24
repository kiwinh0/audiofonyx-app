package org.audiofonyx.app

import androidx.compose.foundation.clickable
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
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
    fun runSearch(term: String) {
        if (busy || term.isBlank()) return
        focus.clearFocus()
        session.submit(term)
    }
    FindField(session.query, uiText(if (offline) R.string.ui_browse_search_downloads else R.string.ui_browse_search_title_artist),
        { if (it.length <= 512) session.query = it; if (it.isEmpty()) session.submitted = null }) { runSearch(session.query) }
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
        LibraryRow(R.drawable.ic_car_recent, term, trailing = {
            PlayerAction(R.drawable.ic_clear, uiText(R.string.ui_browse_forget_term, term)) { session.recent = session.recent - term }
        }) { runSearch(term) }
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
    SectionTabs(searchSections, section, true) { session.section = it }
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
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current), state = scroll,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(entries, key = { it.id }) { entry ->
            LibraryRow(if (artist) R.drawable.ic_car_artist else R.drawable.ic_library, entry.name, local?.groupDetail(artist, entry.id),
                artwork = {
                    AlbumCover(app, account, entry.id, covers, Modifier.size(56.dp).clip(ButtonShape),
                        if (artist) CarArtKind.Artist else CarArtKind.Album, maxPixels = 240,
                        artistName = entry.name.takeIf { artist })
                }) { select(entry) }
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
        PageFrame(entry.name, if (release != null) uiText(R.string.ui_browse_back_artist) else if (term.isBlank()) uiText(R.string.ui_browse_back_section, section.label.lowercase(AppUiText.locale())) else uiText(R.string.ui_browse_back_results), cover = data != null && data.library.tracks.isNotEmpty()) { back() }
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
            val list: @Composable () -> Unit = {
                if (tracks.isEmpty()) EmptyState(section.icon, uiText(R.string.ui_no_matches), uiText(R.string.ui_browse_downloads_try_other))
                else LazyColumn(Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current), state = songList) {
                    itemsIndexed(tracks, key = { _, track -> track.id }) { index, track ->
                        TrackActions(track, canEdit, { play(tracks, index) }, enqueue, albumOrder = entry != null && !showingArtist)
                    }
                }
            }
            if (entry == null) list()
            else CoverPage(entry.name, data.library.groupDetail(showingArtist, entry.id), cover = { modifier ->
                AlbumCover(app, account, entry.id, covers, modifier, if (showingArtist) CarArtKind.Artist else CarArtKind.Album,
                    maxPixels = 800, artistName = entry.name.takeIf { showingArtist })
            }, play = if (tracks.isEmpty()) null else ({
                RoundPlay(58.dp, canEdit, uiText(R.string.ui_play)) { play(tracks, 0) }
            })) {
                if (!showingArtist) DiscNavigation(tracks, songList)
                if (showingArtist) {
                    val albums = data.library.artistAlbums(entry.id)
                    if (albums.isNotEmpty()) {
                        SectionHeading(uiText(R.string.ui_browse_downloaded_albums))
                        CoverTrio(albums) { album, modifier ->
                            Column(modifier.clip(SmallTileShape).clickable { release = album }) {
                                val songs = data.library.albumSongs(album.id)
                                ReleaseCover(app, account, album.id, covers, songs.firstNotNullOfOrNull { it.year })
                                Text(album.name, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(songCount(songs.size), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        SectionHeading(uiText(R.string.ui_songs))
                    }
                }
                list()
            }
        }
    }
}
