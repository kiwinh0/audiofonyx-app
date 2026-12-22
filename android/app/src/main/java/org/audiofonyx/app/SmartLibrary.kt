package org.audiofonyx.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.audiofonyx.app.playback.SmartList
import org.audiofonyx.app.playback.SmartLists
import org.audiofonyx.core.FfiTrack
import kotlin.random.Random

@Composable
internal fun SmartLibrary(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    offline: Boolean,
    canEditQueue: Boolean,
    play: (List<FfiTrack>, Int) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
    selected: SmartList?,
    select: (SmartList?) -> Unit,
) {
    var saving by remember(account) { mutableStateOf<List<FfiTrack>?>(null) }
    var saved by remember(account) { mutableStateOf<String?>(null) }
    var incomplete by remember(account) { mutableStateOf(false) }
    var built by remember(account, offline) { mutableStateOf<SmartLists?>(null) }
    var request by remember(account, offline) { mutableIntStateOf(0) }
    var seed by remember(account, offline) { mutableIntStateOf(Random.nextInt()) }
    var loading by remember(account, offline) { mutableStateOf(true) }
    var failed by remember(account, offline) { mutableStateOf(false) }
    val historyVersion by app.localListening.version.collectAsState()
    val favoriteRevision by app.favoriteRevision.collectAsState()
    val storageRevision by app.downloads.storageRevision.collectAsState()

    fun refresh() {
        seed = Random.nextInt()
        request++
    }

    LaunchedEffect(account, offline, request) {
        loading = true
        failed = false
        try {
            built = app.smartLists(account, seed, refreshFavorites = !offline)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    // Keep an open list stable while navigating its tracks. Refresh when returning to the list index.
    LaunchedEffect(account, offline, historyVersion, favoriteRevision, if (offline) storageRevision else 0, selected, loading) {
        if (selected != null || loading || failed || built == null) return@LaunchedEffect
        try {
            val updated = app.smartLists(account, seed, refreshFavorites = false)
            built = updated.copy(favoritesUnavailable = built?.favoritesUnavailable == true)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }

    BackHandler(selected != null) { select(null) }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) TextButton(onClick = ::refresh) { Text(uiText(R.string.ui_mixes_load_failed)) }

    val lists = built ?: return
    if (lists.favoritesUnavailable) {
        Text(uiText(R.string.ui_mixes_favorites_stale))
    }
    if (lists.offline) Text(uiText(R.string.ui_mixes_offline_hint))

    val active = selected
    if (active == null) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(uiText(R.string.ui_smart_lists_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = ::refresh, enabled = !loading) { Text(uiText(R.string.ui_refresh)) }
        }
        SmartList.entries.forEach { list ->
            val count = lists.entries[list].orEmpty().size
            Surface(onClick = { select(list) }, shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    MixCover(list)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(list.title, style = MaterialTheme.typography.titleMedium)
                        Text(list.description, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(if (count == 1) uiText(R.string.ui_one_song) else uiText(R.string.ui_song_count, count),
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        return
    }

    TextButton(onClick = { select(null) }) { Text(uiText(R.string.ui_mixes_back)) }
    Text(active.title, style = MaterialTheme.typography.headlineSmall)
    val tracks = lists.entries[active].orEmpty()
    if (tracks.isEmpty()) {
        EmptyState(R.drawable.ic_shuffle, uiText(R.string.ui_songs_empty), when {
            offline -> uiText(R.string.ui_smart_empty_offline)
            active == SmartList.Rediscover -> uiText(R.string.ui_smart_empty_old_favorites)
            else -> uiText(R.string.ui_smart_empty_listen_more)
        })
    } else {
        Button(onClick = { play(tracks, 0) }, enabled = canEditQueue) { Text(uiText(R.string.ui_play)) }
        if (app.canManagePlaylists(account)) {
            TextButton(onClick = { saving = tracks; saved = null }) { Text(uiText(R.string.ui_save_as_playlist)) }
        }
        saved?.let { Text(if (incomplete) uiText(R.string.ui_check_saved_tracks, it) else uiText(R.string.ui_playlist_saved, it)) }
        saving?.let { snapshot ->
            CreatePlaylistDialog(app, account, snapshot, active.title) { id, name, complete ->
                saving = null
                if (id != null) {
                    saved = name
                    incomplete = !complete
                }
            }
        }
        TrackPage(tracks, null, canEditQueue, { track ->
            play(tracks, tracks.indexOfFirst { it.id == track.id })
        }, enqueue)
    }
    if (active == SmartList.Mix) {
        TextButton(onClick = ::refresh, enabled = !loading) { Text(uiText(R.string.ui_new_mix)) }
    }
}

@Composable
internal fun MixCover(list: SmartList) {
    val (accent, center) = when (list) {
        SmartList.Mix -> Color(0xFF80EBC6) to Offset(.3f, .65f)
        SmartList.MostPlayed -> Color(0xFFFFB671) to Offset(.8f, .8f)
        SmartList.Recent -> Color(0xFF99BFFF) to Offset(.45f, .2f)
        SmartList.Rediscover -> Color(0xFFF1A3D6) to Offset(.85f, .38f)
    }
    val background = Brush.linearGradient(listOf(Color(0xFF182840), accent))
    Canvas(Modifier.size(80.dp).clip(MaterialTheme.shapes.medium).background(background)) {
        val origin = Offset(center.x * size.width, center.y * size.height)
        for (ring in 1..11) {
            drawCircle(Color(0xFF10243B), size.width * ring / 11f, origin, style = Stroke(width = 3.dp.toPx()))
        }
        drawCircle(accent, 4.dp.toPx(), origin)
    }
}
