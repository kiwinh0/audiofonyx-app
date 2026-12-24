package org.audiofonyx.app

import org.audiofonyx.app.playback.CarArtKind
import androidx.compose.ui.graphics.ImageBitmap
import android.util.LruCache
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiMusicEntry

internal enum class FavoriteView(private val labelRes: Int, val icon: Int) {
    Tracks(R.string.ui_tracks, R.drawable.ic_car_music), Albums(R.string.ui_albums, R.drawable.ic_library),
    Artists(R.string.ui_artists, R.drawable.ic_car_artist),;

    val label: String get() = uiText(labelRes)
}

@Composable
internal fun FavoriteViewPicker(current: FavoriteView, select: (FavoriteView) -> Unit) {
    ConnectedTabs(FavoriteView.entries.map { TabItem(it, it.label, it.icon) }, current, select = select)
}

internal class CollectionFavorite(val active: Boolean?, val busy: Boolean, val failed: Boolean, val press: () -> Unit)

@Composable
internal fun rememberCollectionFavorite(
    app: AudiofonyxApplication, account: SavedAudioAccount, kind: FfiMusicCollection, id: String,
): CollectionFavorite {
    val scope = rememberCoroutineScope()
    val revision by app.favoriteRevision.collectAsState()
    var active by remember(account, kind, id) { mutableStateOf<Boolean?>(null) }
    var busy by remember(account, kind, id) { mutableStateOf(false) }
    var failed by remember(account, kind, id) { mutableStateOf(false) }
    var retry by remember(account, kind, id) { mutableIntStateOf(0) }
    LaunchedEffect(account, kind, id, revision, retry) {
        try {
            val result = app.favoriteCollections(account)
            active = if (kind == FfiMusicCollection.ARTIST) result.artists.any { it.id == id }
                else result.albums.any { it.id == id }
            failed = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            active = null
            failed = true
        }
    }
    return CollectionFavorite(active, busy, failed) {
        val current = active
        if (current == null) retry++
        else {
            busy = true
            failed = false
            scope.launch {
                try {
                    app.setCollectionFavorite(account, kind, id, !current)
                    active = !current
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    busy = false
                }
            }
        }
    }
}

@Composable
internal fun RowScope.FavoriteAction(favorite: CollectionFavorite, index: Int, count: Int, named: Boolean = false) = ConnectedAction(
    if (favorite.active == true) R.drawable.ic_car_favorite else R.drawable.ic_heart_outline,
    uiText(if (favorite.active == true) R.string.ui_remove_favorite else R.string.ui_add_favorite), index, count,
    enabled = favorite.active != null && !favorite.busy, active = favorite.active == true, named = named, action = favorite.press)

@Composable
internal fun FavoriteProblem(favorite: CollectionFavorite) {
    if (!favorite.failed) return
    if (favorite.active == null) TextButton(onClick = favorite.press) { Text(uiText(R.string.ui_retry_favorites)) }
    else Notice(uiText(R.string.ui_favorite_change_failed), error = true)
}

@Composable
internal fun FavoriteCollectionsList(
    app: AudiofonyxApplication, account: SavedAudioAccount, view: FavoriteView,
    open: (FfiMusicEntry) -> Unit,
) {
    val revision by app.favoriteRevision.collectAsState()
    var retries by remember(account, view) { mutableIntStateOf(0) }
    var failed by remember(account, view) { mutableStateOf(false) }
    val entries by produceState<List<FfiMusicEntry>?>(null, account, view, revision, retries) {
        value = null
        failed = false
        try {
            val result = app.favoriteCollections(account)
            value = if (view == FavoriteView.Artists) result.artists.map { FfiMusicEntry(it.id, it.name) }
                else result.albums.map { FfiMusicEntry(it.id, it.title) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val icon = if (view == FavoriteView.Artists) R.drawable.ic_car_artist else R.drawable.ic_library
    val current = entries
    val covers = remember(account) { LruCache<String, ImageBitmap>(32) }
    when {
        failed -> {
            Notice(uiText(R.string.ui_favorite_load_failed), error = true)
            TextButton(onClick = { retries++ }) { Text(uiText(R.string.ui_retry)) }
        }
        current == null -> Notice(uiText(R.string.ui_favorites_loading), busy = true)
        current.isEmpty() -> EmptyState(icon, uiText(R.string.ui_favorites_empty), uiText(R.string.ui_favorites_help))
        else -> LazyVerticalGrid(GridCells.Adaptive(140.dp),
            Modifier.fillMaxWidth().heightIn(max = LocalPageHeight.current),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(current, key = { it.id }) { row ->
                val artist = view == FavoriteView.Artists
                CoverTile(row.name, null, { open(row) }) { modifier ->
                    AlbumCover(app, account, row.id, covers, modifier, if (artist) CarArtKind.Artist else CarArtKind.Album,
                        artistName = row.name.takeIf { artist })
                }
            }
        }
    }
}
