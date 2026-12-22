package org.audiofonyx.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiMusicEntry

internal enum class FavoriteView(private val labelRes: Int) {
    Tracks(R.string.ui_tracks), Albums(R.string.ui_albums), Artists(R.string.ui_artists),;

    val label: String get() = uiText(labelRes)
}

@Composable
internal fun FavoriteViewPicker(current: FavoriteView, select: (FavoriteView) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FavoriteView.entries.forEach { view ->
            FilterChip(selected = view == current, onClick = { select(view) }, label = { Text(view.label) })
        }
    }
}

@Composable
internal fun CollectionFavoriteButton(
    app: AudiofonyxApplication, account: SavedAudioAccount, kind: FfiMusicCollection, id: String,
) {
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
    val observed = active
    if (failed && observed == null) {
        TextButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry_favorites)) }
    } else {
        TextButton(enabled = observed != null && !busy, onClick = {
            val current = active ?: return@TextButton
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
        }) { Text(if (observed == true) uiText(R.string.ui_remove_favorite) else uiText(R.string.ui_add_favorite)) }
    }
    if (failed && observed != null) Notice(uiText(R.string.ui_favorite_change_failed), error = true)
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
    when {
        failed -> {
            Notice(uiText(R.string.ui_favorite_load_failed), error = true)
            TextButton(onClick = { retries++ }) { Text(uiText(R.string.ui_retry)) }
        }
        current == null -> Notice(uiText(R.string.ui_favorites_loading), busy = true)
        current.isEmpty() -> EmptyState(icon, uiText(R.string.ui_favorites_empty), uiText(R.string.ui_favorites_help))
        else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
            items(current, key = { it.id }) { row ->
                LibraryRow(icon, row.name) { open(row) }
            }
        }
    }
}
