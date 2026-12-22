package org.audiofonyx.app

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.animation.Crossfade
import org.audiofonyx.app.playback.CarArtKind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.key
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.audiofonyx.core.FfiAudiofonyxMusicOrder
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack

private const val PAGE_SIZE = 60

@Composable
internal fun AlbumBrowser(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    libraryId: String?,
    canEditQueue: Boolean,
    onPlay: (List<FfiTrack>, Int) -> Unit,
    onQueueTrack: (FfiTrack, Boolean) -> Unit,
    selected: FfiMusicEntry?,
    backLabel: String = stringResource(R.string.browse_back_albums),
    openCredit: ((FfiMusicEntry) -> Unit)? = null,
    select: (FfiMusicEntry?) -> Unit,
) {
    val covers = remember(account) { LruCache<String, ImageBitmap>(32) }
    var genre by rememberSaveable(account.credentialReference) { mutableStateOf<String?>(null) }
    var year by rememberSaveable(account.credentialReference) { mutableStateOf<String?>(null) }
    var order by rememberSaveable(account.credentialReference) { mutableStateOf(FfiAudiofonyxMusicOrder.LIBRARY) }
    val filter = NativeMusicFilter(genre, year, order)

    BackHandler(selected != null) { select(null) }

    var compact by remember(account) { mutableStateOf(app.prefersAlbumList(account)) }
    fun setListView(enabled: Boolean) {
        if (compact == enabled) return
        compact = enabled
        app.setAlbumList(account, enabled)
    }
    val gridState = key(account, libraryId, filter) { rememberLazyGridState() }
    val page = remember(account, libraryId, filter) { AlbumPageMemory() }
    val album = selected
    if (album != null) {
        var credit by remember(account, libraryId, album.id) { mutableStateOf<FfiMusicEntry?>(null) }
        val artist = credit
        if (artist != null) {
            ArtistBrowser(app, account, libraryId, canEditQueue, onPlay, onQueueTrack,
                app.state().libraryRevision, artist, stringResource(R.string.browse_back_album)) { credit = null }
            return
        }
        TextButton(onClick = { select(null) }) { Text(backLabel) }
        var actualTitle by remember(account, libraryId, album.id) { mutableStateOf<String?>(null) }
        val displayTitle = actualTitle ?: album.name.ifBlank { stringResource(R.string.browse_album_category) }
        CollectionHeader(stringResource(R.string.browse_album_category), displayTitle, artwork = { modifier ->
            AlbumCover(app, account, album.id, covers, modifier)
        })
        CollectionFavoriteButton(app, account, org.audiofonyx.core.FfiMusicCollection.ALBUM, album.id)
        CollectionDownload(app, account, "album:${album.id}", stringResource(R.string.browse_download_album)) { start, limit ->
            app.downloadCollectionPage(account, album.id, playlist = false, start, limit)
        }
        NativeAlbumSongs(app, account, album.id, canEditQueue, onPlay, onQueueTrack,
            onTitle = { actualTitle = it }) { entry ->
            ArtistLinks(app, account, listOf(entry), covers, openCredit ?: { credit = it })
        }
        return
    }

    NativeMusicFilters(app, account, albums = true, filter) { genre = it.genre; year = it.year; order = it.order }
    key(account, libraryId, filter) {
        PagedCatalog(
            load = { start ->
                val (loaded, next) = app.nativeAlbumPage(account, start, PAGE_SIZE.toUInt(), filter)
                page.next = next
                loaded.distinctBy { it.id }.filter { page.seen.add(it.id) } to next
            },
            initial = page.rows, initialNext = page.next,
            onLoaded = { page.rows = it },
            emptyMessage = stringResource(if (filter.isDefault) R.string.browse_no_albums else R.string.browse_no_filtered_albums),
        ) { entries, more ->
            CollectionToolbar(stringResource(R.string.browse_albums), entries.size,
                pluralStringResource(R.plurals.browse_loaded_albums, entries.size, entries.size),
                compact, more != null, ::setListView)
            LazyVerticalGrid(
                state = gridState,
                columns = if (compact) GridCells.Fixed(1) else GridCells.Adaptive(140.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp),
            ) {
                items(entries, key = { it.id }) { entry ->
                    val subtitle = listOf(entry.artist, entry.year).filter { it.isNotBlank() }.joinToString(" · ")
                    CollectionTile(entry.title, subtitle, compact, { select(FfiMusicEntry(entry.id, entry.title)) }) { modifier ->
                        AlbumCover(app, account, entry.id, covers, modifier, maxPixels = if (compact) 240 else 400)
                    }
                }
                if (more != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = more) { Text(stringResource(R.string.browse_more_albums)) }
                }
            }
        }
    }
}

private class AlbumPageMemory {
    var rows = emptyList<org.audiofonyx.core.FfiAudiofonyxAlbum>()
    var next: UInt? = 0u
    val seen = hashSetOf<String>()
}

@Composable
internal fun AlbumCover(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    albumId: String?,
    cache: LruCache<String, ImageBitmap>,
    modifier: Modifier,
    kind: CarArtKind = CarArtKind.Album,
    maxPixels: Int = 400,
    artistName: String? = null,
) {
    val artwork = rememberArtwork(app, account, albumId, cache, kind, maxPixels, artistName)
    Surface(modifier = modifier.aspectRatio(1f), color = MaterialTheme.colorScheme.secondaryContainer) {
        Crossfade(targetState = artwork, animationSpec = motion(240), label = uiText(R.string.ui_browse_artwork_label)) { image ->
            Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                if (image == null) {
                    val gradient = remember { Brush.linearGradient(listOf(Ink, Lagoon)) }
                    Box(Modifier.matchParentSize().background(gradient), contentAlignment = Alignment.Center) {
                        Icon(painterResource(if (albumId?.startsWith("podcast-show:") == true) R.drawable.ic_podcast else kind.placeholder), null, Modifier.fillMaxWidth(.38f).aspectRatio(1f), tint = Mint)
                    }
                } else Image(image, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}

@Composable
internal fun rememberArtwork(
    app: AudiofonyxApplication, account: SavedAudioAccount, albumId: String?,
    cache: LruCache<String, ImageBitmap>, kind: CarArtKind = CarArtKind.Album,
    maxPixels: Int = 400,
    artistName: String? = null,
): ImageBitmap? {
    val cacheKey = albumId?.let { "${kind.name}:$maxPixels:$it:$artistName" }
    var artwork by remember(account, cache, cacheKey) { mutableStateOf(cacheKey?.let(cache::get)) }
    LaunchedEffect(account, cache, cacheKey) {
        if (artwork != null || albumId == null) return@LaunchedEffect
        val image = try {
            withContext(Dispatchers.IO) {
                val bytes = app.carArtworkBytes(account, kind, albumId, artistName) ?: return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return@withContext null
                val options = BitmapFactory.Options()
                while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > maxPixels) {
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (image != null) {
            cache.put(cacheKey ?: return@LaunchedEffect, image)
            artwork = image
        }
    }

    return artwork
}

@Composable
internal fun <T> CatalogPage(
    load: suspend (UInt) -> List<T>,
    emptyMessage: String,
    initial: List<T> = emptyList(),
    onLoaded: (List<T>) -> Unit = {},
    content: @Composable (List<T>, (() -> Unit)?) -> Unit,
) {
    PagedCatalog(
        load = { start ->
            val rows = load(start)
            rows to (start + rows.size.toUInt()).takeIf { rows.size == PAGE_SIZE }
        },
        initial = initial, onLoaded = onLoaded, emptyMessage = emptyMessage, content = content,
    )
}

// Keep the raw provider cursor separate from the visible row count. The
// server can cap pages or include entries that are filtered out locally.
internal class CollectionPager {
    var rows = emptyList<FfiMusicEntry>()
    var next: UInt? = 0u
    val seen = hashSetOf<String>()
}

@Composable
internal fun CollectionPages(
    pager: CollectionPager,
    load: suspend (UInt) -> Pair<List<FfiMusicEntry>, UInt?>,
    emptyMessage: String,
    content: @Composable (List<FfiMusicEntry>, (() -> Unit)?) -> Unit,
) {
    PagedCatalog(
        load = { start ->
            val (page, offset) = load(start)
            check(offset == null || offset > start)
            val added = page.distinctBy { it.id }.filterNot { it.id in pager.seen }
            check(page.isEmpty() || added.isNotEmpty() || offset == null)
            added.forEach { pager.seen.add(it.id) }
            pager.next = offset
            added to offset
        },
        initial = pager.rows, initialNext = pager.next,
        onLoaded = { pager.rows = it }, emptyMessage = emptyMessage, content = content,
    )
}

@Composable
internal fun <T> PagedCatalog(
    load: suspend (UInt) -> Pair<List<T>, UInt?>,
    emptyMessage: String,
    initial: List<T> = emptyList(),
    initialNext: UInt? = initial.size.toUInt().takeIf { initial.size % PAGE_SIZE == 0 },
    onLoaded: (List<T>) -> Unit = {},
    content: @Composable (List<T>, (() -> Unit)?) -> Unit,
) {
    var entries by remember { mutableStateOf(initial) }
    var loading by remember { mutableStateOf(initial.isEmpty()) }
    var next by remember { mutableStateOf(initialNext) }
    var failed by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf(0) }
    LaunchedEffect(request) {
        if (request == 0 && initial.isNotEmpty()) return@LaunchedEffect
        loading = true
        failed = false
        try {
            while (true) {
                val start = next ?: break
                val (page, offset) = load(start)
                check(offset == null || offset > start)
                next = offset
                if (page.isNotEmpty()) {
                    entries += page
                    onLoaded(entries)
                    break
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
    if (entries.isNotEmpty()) content(entries, if (next != null && !loading && !failed) ({ request++ }) else null)
    when {
        loading -> Notice(stringResource(R.string.browse_loading), busy = true)
        failed -> {
            Notice(stringResource(R.string.browse_detail_error), error = true)
            androidx.compose.material3.OutlinedButton(onClick = { request++ }) { Text(stringResource(R.string.browse_retry)) }
        }
        entries.isEmpty() -> EmptyState(R.drawable.ic_library, stringResource(R.string.browse_empty), emptyMessage)
    }
}

@Composable
internal fun TrackPage(
    tracks: List<FfiTrack>,
    more: (() -> Unit)?,
    canEditQueue: Boolean,
    play: (FfiTrack) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
) {
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
        items(tracks) { track -> TrackActions(track, canEditQueue, play, enqueue) }
        if (more != null) item { TextButton(onClick = more) { Text(stringResource(R.string.browse_more_songs)) } }
    }
}
