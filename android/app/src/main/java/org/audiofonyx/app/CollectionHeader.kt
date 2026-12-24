package org.audiofonyx.app

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.lazy.LazyListState
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.audiofonyx.core.FfiTrack

internal fun songCount(size: Int) = AppUiText.count(R.plurals.browse_song_count, size)

@Composable
internal fun FavoritesLibrary(
    app: AudiofonyxApplication, account: SavedAudioAccount, tracks: List<FfiTrack>, more: (() -> Unit)?,
    canPlay: Boolean, play: (List<FfiTrack>, Int) -> Unit, single: (FfiTrack) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
) {
    if (tracks.isNotEmpty()) {
        ConnectedActions {
            ConnectedAction(R.drawable.ic_play, uiText(R.string.ui_listen), 0, 2, enabled = canPlay, named = true) { play(tracks, 0) }
            ConnectedAction(R.drawable.ic_shuffle, stringResource(R.string.browse_shuffle), 1, 2, enabled = canPlay) { play(tracks.shuffled(), 0) }
        }
        SettingHint(if (more != null) "≥ ${songCount(tracks.size)}" else songCount(tracks.size))
    }
    TrackPage(tracks, more, canPlay, single, enqueue)
}

internal fun albumCount(size: Int) = AppUiText.count(R.plurals.browse_album_count, size)

@Composable
internal fun DiscNavigation(tracks: List<FfiTrack>, list: LazyListState) {
    val discs = remember(tracks) { albumDiscs(tracks) }
    if (discs.size < 2) return
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val current by remember(list, discs) {
        derivedStateOf {
            val first = list.firstVisibleItemIndex
            if (list.canScrollBackward && !list.canScrollForward) discs.last().number
            else discs.lastOrNull { it.first <= first }?.number
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.End) {
        ChoiceButton(uiText(R.string.ui_disc_number, current ?: discs.first().number), discs.map { disc ->
            disc to listOfNotNull(uiText(R.string.ui_disc_number, disc.number), disc.durationMs?.let(::playbackTime)).joinToString(" · ")
        }) { disc -> scope.launch { list.revealItem(disc.first, reduced) } }
    }
}

/** One cover treatment, typography and compact layout for albums and shows. */
@Composable
internal fun CollectionTile(
    title: String, subtitle: String?, compact: Boolean, open: () -> Unit,
    artwork: @Composable (Modifier) -> Unit,
) {
    if (compact) LibraryRow(R.drawable.ic_library, title, subtitle,
        artwork = { artwork(Modifier.size(52.dp).clip(ButtonShape)) }, onClick = open)
    else CoverTile(title, subtitle, open, artwork = artwork)
}
