package org.audiofonyx.app

import androidx.compose.ui.text.font.FontWeight
import org.audiofonyx.app.playback.owns
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiAudiofonyxPodcast
import org.audiofonyx.core.FfiAudiofonyxPodcastEpisode
import org.audiofonyx.core.FfiTrack

/** Shows whose episodes are read ahead, for their covers and the list of new episodes. */
private const val SHOWS_AHEAD = 12

@Composable
internal fun NativePodcastBrowser(
    app: AudiofonyxApplication, account: SavedAudioAccount, canPlay: Boolean, play: (FfiTrack, Long) -> Unit,
) {
    var selected by remember(account) { mutableStateOf<FfiAudiofonyxPodcast?>(null) }
    var shows by remember(account) { mutableStateOf<List<FfiAudiofonyxPodcast>?>(null) }
    var retry by remember(account) { mutableIntStateOf(0) }
    var failed by remember(account) { mutableStateOf(false) }
    val known = remember(account) { mutableStateMapOf<String, List<FfiAudiofonyxPodcastEpisode>>() }
    val covers = remember(account) { LruCache<String, ImageBitmap>(24) }
    val show = selected
    var opened by remember(account, show?.id) { mutableStateOf(false) }

    BackHandler(show != null) { selected = null }
    LaunchedEffect(account, show?.id, retry) {
        failed = false
        try {
            if (show != null) {
                known[show.id] = app.nativePodcastEpisodes(account, show.id)
                opened = true
                return@LaunchedEffect
            }
            val list = app.nativePodcasts(account)
            shows = list
            for (podcast in list.filter { it.readyCount > 0u }.take(SHOWS_AHEAD)) {
                if (podcast.id in known) continue
                try {
                    known[podcast.id] = app.nativePodcastEpisodes(account, podcast.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Its page asks again and says what went wrong.
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    fun start(track: FfiTrack) =
        play(track, app.savedPlayback(account)?.takeIf { it.currentTrack.id == track.id }?.positionMs ?: 0L)

    if (failed) {
        if (show != null) PageFrame(show.title, uiText(R.string.ui_podcasts_back)) { selected = null }
        Notice(uiText(R.string.ui_podcasts_load_failed), error = true)
        OutlinedButton(onClick = { retry++ }) { Text(uiText(R.string.ui_retry)) }
        return
    }
    if (show != null) {
        val episodes = known[show.id]
        val picture = episodes?.firstOrNull { it.track.hasCover }?.track?.id
        PageFrame(show.title, uiText(R.string.ui_podcasts_back), cover = true) { selected = null }
        CoverPage(show.title, show.author, play = null, cover = {
            AlbumCover(app, account, picture ?: "podcast-show:", covers, it, CarArtKind.Track, 800)
        }) {
            when {
                episodes == null -> Notice(uiText(R.string.ui_episodes_loading), busy = true)
                episodes.isEmpty() && opened ->
                    EmptyState(R.drawable.ic_podcast, uiText(R.string.ui_episodes_empty), uiText(R.string.ui_episodes_empty_help))
                else -> {
                    PageHeading(uiText(R.string.ui_episodes_available, episodes.size.toUInt()))
                    episodes.forEach { EpisodeRow(app, account, it.track, episodeLength(it.track), canPlay) { start(it.track) } }
                }
            }
        }
        return
    }
    val list = shows
    when {
        list == null -> Notice(uiText(R.string.ui_podcasts_loading), busy = true)
        list.isEmpty() -> EmptyState(R.drawable.ic_podcast, uiText(R.string.ui_podcasts_empty), uiText(R.string.ui_podcasts_add_help))
        else -> {
            val fresh = list.flatMap { known[it.id].orEmpty() }.sortedByDescending { it.publishedAt.orEmpty() }
            HalfHeard(app, account, covers, fresh.map { it.track }, canPlay, ::start)
            if (fresh.isNotEmpty()) {
                PageHeading(stringResource(R.string.podcast_new_episodes))
                fresh.take(4).forEach { EpisodeRow(app, account, it.track, episodeLength(it.track), canPlay) { start(it.track) } }
            }
            PageHeading(stringResource(R.string.podcast_shows))
            list.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { podcast ->
                        val picture = known[podcast.id]?.firstOrNull { it.track.hasCover }?.track?.id
                        CoverTile(podcast.title, uiText(R.string.ui_episodes_available, podcast.readyCount), { selected = podcast }, Modifier.weight(1f)) {
                            AlbumCover(app, account, picture ?: "podcast-show:", covers, it, CarArtKind.Track)
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

private fun episodeLength(track: FfiTrack): String? = track.playableSeconds()?.let { playbackTime((it * 1000).toLong()) }

/** The episode heard last that still has something left, in the colour of its cover. */
@Composable
private fun HalfHeard(
    app: AudiofonyxApplication, account: SavedAudioAccount, covers: LruCache<String, ImageBitmap>,
    episodes: List<FfiTrack>, canPlay: Boolean, play: (FfiTrack) -> Unit,
) {
    val plays by app.localListening.version.collectAsState()
    val pending by produceState<Pair<FfiTrack, Long>?>(null, account, episodes, plays) {
        value = withContext(Dispatchers.IO) {
            val progress = LocalEpisodeProgress(app)
            val recent = app.localListening.history(account).map { it.track }.filter { it.releaseKind == "podcast" && account.owns(it) }
            (recent + episodes).distinctBy { it.id }.firstNotNullOfOrNull { track ->
                val position = progress.checkpoint(account, track.id)
                (track to position).takeIf { position > 0 }
            }
        }
    }
    val (track, position) = pending ?: return
    val picture = rememberArtwork(app, account, track.id, covers, CarArtKind.Track)
    val tint by produceState<androidx.compose.ui.graphics.Color?>(null, picture) {
        value = picture?.let { withContext(Dispatchers.Default) { coverTint(it) } }
    }
    val duration = track.playableSeconds()?.let { (it * 1000).toLong() }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
        color = lerp(MaterialTheme.colorScheme.surface, tint ?: PlainTint, if (isDarkTheme()) .52f else .26f),
        contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                AlbumCover(app, account, if (track.hasCover) track.id else "podcast-show:", covers, Modifier.size(104.dp).clip(CoverShape), CarArtKind.Track)
                Column(Modifier.weight(1f)) {
                    Text(track.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    track.artist?.let { Text(it, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
            Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    if (duration != null) ThickProgress(position.toFloat() / duration)
                    Text(episodeProgressLabel(position, duration), style = MaterialTheme.typography.bodySmall)
                }
                RoundPlay(58.dp, canPlay, uiText(R.string.ui_continue_playing)) { play(track) }
            }
        }
    }
}
