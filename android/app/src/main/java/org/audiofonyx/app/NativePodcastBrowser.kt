package org.audiofonyx.app

import androidx.activity.compose.BackHandler
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import org.audiofonyx.core.FfiAudiofonyxPodcast
import org.audiofonyx.core.FfiAudiofonyxPodcastEpisode
import org.audiofonyx.core.FfiTrack

@Composable
internal fun NativePodcastBrowser(
    app: AudiofonyxApplication, account: SavedAudioAccount, canPlay: Boolean, play: (FfiTrack, Long) -> Unit,
) {
    var selected by remember(account) { mutableStateOf<FfiAudiofonyxPodcast?>(null) }
    var shows by remember(account) { mutableStateOf<List<FfiAudiofonyxPodcast>?>(null) }
    var retry by remember(account) { mutableIntStateOf(0) }
    var failed by remember(account) { mutableStateOf(false) }
    val show = selected
    var episodes by remember(account, show?.id) { mutableStateOf<List<FfiAudiofonyxPodcastEpisode>?>(null) }

    BackHandler(show != null) { selected = null }
    LaunchedEffect(account, show?.id, retry) {
        failed = false
        try {
            if (show == null) shows = app.nativePodcasts(account)
            else episodes = app.nativePodcastEpisodes(account, show.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }

    if (show != null) {
        OutlinedButton(onClick = { selected = null }) { Text(uiText(R.string.ui_podcasts_back)) }
        ScreenHeading(show.title, show.author.takeIf(String::isNotBlank))
    }
    when {
        failed -> {
            Notice(uiText(R.string.ui_podcasts_load_failed), error = true)
            OutlinedButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry)) }
        }
        show == null && shows == null -> Notice(uiText(R.string.ui_podcasts_loading), busy = true)
        show != null && episodes == null -> Notice(uiText(R.string.ui_episodes_loading), busy = true)
        show == null && shows.orEmpty().isEmpty() ->
            EmptyState(R.drawable.ic_podcast, uiText(R.string.ui_podcasts_empty), uiText(R.string.ui_podcasts_add_help))
        show != null && episodes.orEmpty().isEmpty() ->
            EmptyState(R.drawable.ic_podcast, uiText(R.string.ui_episodes_empty), uiText(R.string.ui_episodes_empty_help))
        show == null -> shows.orEmpty().forEach { podcast ->
            LibraryRow(R.drawable.ic_podcast, podcast.title,
                listOf(podcast.author, uiText(R.string.ui_episodes_available, podcast.readyCount)).filter(String::isNotBlank).joinToString(" · ")) {
                selected = podcast
            }
        }
        else -> episodes.orEmpty().forEach { episode ->
            val track = episode.track
            LibraryRow(R.drawable.ic_podcast, track.title, track.artist, enabled = canPlay,
                artwork = { TrackThumbnail(app, account, track) }) {
                val resume = app.savedPlayback(account)?.takeIf { it.currentTrack.id == track.id }?.positionMs ?: 0L
                play(track, resume)
            }
        }
    }
}
