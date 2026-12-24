package org.audiofonyx.app

import androidx.compose.foundation.shape.RoundedCornerShape
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiAudiofonyxAlbum
import org.audiofonyx.core.FfiAudiofonyxArtist
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack

private enum class ArtistContent { Albums, Songs }

@Composable
internal fun ArtistBrowser(
    app: AudiofonyxApplication, account: SavedAudioAccount, libraryId: String?,
    canEditQueue: Boolean, play: (List<FfiTrack>, Int) -> Unit, enqueue: (FfiTrack, Boolean) -> Unit,
    revision: Int, initialArtist: FfiMusicEntry? = null,
    exitLabel: String = stringResource(R.string.browse_back_results),
    onExit: (() -> Unit)? = null,
) = key(account, libraryId, initialArtist?.id) {
    val directoryRevision by app.directoryRevision.collectAsState()
    val visits = remember { mutableStateListOf<FfiMusicEntry>().apply { initialArtist?.let { add(it) } } }
    val directoryGrid = rememberLazyGridState()
    var directoryRows by remember(revision, directoryRevision) { mutableStateOf(emptyList<FfiAudiofonyxArtist>()) }
    var directoryNext by remember(revision, directoryRevision) { mutableStateOf<UInt?>(0u) }
    val portraits = remember(account, directoryRevision) { LruCache<String, ImageBitmap>(32) }
    var release by remember { mutableStateOf<FfiMusicEntry?>(null) }
    val artist = visits.lastOrNull()
    fun visit(entry: FfiMusicEntry) {
        val existing = visits.indexOfFirst { it.id == entry.id }
        if (existing >= 0) {
            while (visits.lastIndex > existing) visits.removeAt(visits.lastIndex)
        } else {
            if (visits.size >= 12) visits.removeAt(1)
            visits.add(entry)
        }
    }
    fun leaveArtist() {
        if (visits.size == 1 && onExit != null) onExit() else if (visits.isNotEmpty()) visits.removeAt(visits.lastIndex)
    }
    BackHandler(artist != null) { if (release != null) release = null else leaveArtist() }
    if (artist == null) key(revision, directoryRevision) {
        PagedCatalog(
            initial = directoryRows, initialNext = directoryNext, onLoaded = { directoryRows = it },
            load = { start ->
                app.nativeArtistPage(account, start, 60u).also { directoryNext = it.second }
            },
            emptyMessage = stringResource(R.string.browse_no_artists),
        ) { entries, more ->
            LazyVerticalGrid(
                GridCells.Adaptive(140.dp), Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current),
                state = directoryGrid, horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(entries.distinctBy { it.id }, key = { it.id }) { entry ->
                    CoverTile(entry.name, pluralStringResource(R.plurals.browse_album_count, entry.albumCount.toInt(), entry.albumCount.toInt()),
                        { visit(FfiMusicEntry(entry.id, entry.name)) }) { modifier ->
                        AlbumCover(app, account, entry.id, portraits, modifier, CarArtKind.Artist, artistName = entry.name)
                    }
                }
                if (more != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = more) { Text(stringResource(R.string.browse_more_artists)) }
                }
            }
        }
    } else key(artist.id, revision, directoryRevision) {
        var content by remember { mutableStateOf(ArtistContent.Albums) }
        val albumsGrid = rememberLazyGridState()
        var albumRows by remember { mutableStateOf(emptyList<FfiAudiofonyxAlbum>()) }
        var albumNext by remember { mutableStateOf<UInt?>(0u) }
        val album = release
        if (album != null) {
            AlbumBrowser(app, account, libraryId, canEditQueue, play, enqueue, album, stringResource(R.string.browse_back_artist),
                openCredit = { entry ->
                    if (entry.id != artist.id) {
                        release = null
                        visit(entry)
                    }
                }) { release = it }
        } else {
            val previous = visits.getOrNull(visits.lastIndex - 1)
            PageFrame(artist.name, when {
                previous != null -> stringResource(R.string.browse_back_named, previous.name)
                onExit != null -> exitLabel
                else -> stringResource(R.string.browse_back_artists)
            }, cover = true, back = ::leaveArtist)
            val favorite = rememberCollectionFavorite(app, account, org.audiofonyx.core.FfiMusicCollection.ARTIST, artist.id)
            CoverPage(artist.name, null, cover = { modifier ->
                AlbumCover(app, account, artist.id, portraits, modifier, CarArtKind.Artist, maxPixels = 800, artistName = artist.name)
            }, play = null) {
            ConnectedActions { FavoriteAction(favorite, 0, 1, named = true) }
            FavoriteProblem(favorite)
            Spacer(Modifier.height(10.dp))
            ConnectedTabs(listOf(
                TabItem(ArtistContent.Albums, stringResource(R.string.browse_albums), R.drawable.ic_library),
                TabItem(ArtistContent.Songs, stringResource(R.string.browse_songs), R.drawable.ic_car_music),
            ), content) { content = it }
            if (content == ArtistContent.Albums) key("artist-albums") {
                PagedCatalog(
                    load = { start ->
                        app.nativeAlbumPage(account, start, 60u, artistId = artist.id).also { albumNext = it.second }
                    },
                    initial = albumRows, initialNext = albumNext, onLoaded = { albumRows = it },
                    emptyMessage = stringResource(R.string.browse_no_artist_albums),
                ) { entries, more ->
                    LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current),
                        state = albumsGrid, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(entries.distinctBy { it.id }, key = { it.id }) { row ->
                            val detail = listOf(row.year, pluralStringResource(R.plurals.browse_song_count, row.trackCount.toInt(), row.trackCount.toInt()))
                                .filter { it.isNotBlank() }.joinToString(" · ")
                            CollectionTile(row.title, detail, false, { release = FfiMusicEntry(row.id, row.title) }) { modifier ->
                                AlbumCover(app, account, row.id, portraits, modifier)
                            }
                        }
                        if (more != null) item(span = { GridItemSpan(maxLineSpan) }) {
                            TextButton(onClick = more) { Text(stringResource(R.string.browse_more_albums)) }
                        }
                    }
                }
            } else key("artist-songs") {
                PagedCatalog(
                    load = { start -> app.browseArtistTracks(account, artist.id, start, 60u).let { tracks ->
                        tracks to (start + tracks.size.toUInt()).takeIf { tracks.size == 60 }
                    } },
                    emptyMessage = stringResource(R.string.browse_no_artist_songs),
                ) { tracks, more ->
                    TrackPage(tracks, more, canEditQueue, { chosen ->
                        val index = tracks.indexOfFirst { it.id == chosen.id }
                        if (index >= 0) play(tracks, index)
                    }, enqueue)
                }
            }
            }
        }
    }
}

@Composable
internal fun ReleaseCover(
    app: AudiofonyxApplication, account: SavedAudioAccount, id: String,
    cache: LruCache<String, ImageBitmap>, year: Int?,
) {
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)) {
        AlbumCover(app, account, id, cache, Modifier.fillMaxWidth())
        if (year != null && year > 0) {
            Text(year.toString(), Modifier.align(Alignment.BottomEnd).padding(7.dp)
                .background(Color.Black.copy(alpha = .78f), RoundedCornerShape(8.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}
