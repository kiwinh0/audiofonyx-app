package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.app.playback.SmartList
import org.audiofonyx.app.playback.SmartLists
import org.audiofonyx.core.FfiAudiofonyxMusicOrder
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack
import kotlin.random.Random

private val shelfLists = mapOf(
    HomeBlock.Recent to SmartList.Recent,
    HomeBlock.MostPlayed to SmartList.MostPlayed,
    HomeBlock.Rediscover to SmartList.Rediscover,
)

/** What the library has just received: its records, and the songs that brought them. */
private data class Arrivals(val albums: List<FfiMusicEntry>, val songs: List<FfiTrack>)

@Composable
internal fun ListeningHome(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    connection: AudioConnectionState,
    playback: PlaybackUiState,
    picture: ImageBitmap?,
    playPause: () -> Unit,
    openPlayer: () -> Unit,
    play: (List<FfiTrack>, Int) -> Unit,
    open: (LibrarySection) -> Unit,
    openMix: (SmartList) -> Unit,
    openAlbum: (FfiMusicEntry) -> Unit,
    notices: @Composable () -> Unit,
) {
    var layout by remember(account) { mutableStateOf(app.homeLayout(account)) }
    val offline = connection.offlineOnly
    val canPlay = playback.canEditQueue
    val covers = remember(account) { LruCache<String, ImageBitmap>(24) }
    val history by app.localListening.version.collectAsState()
    val favorites by app.favoriteRevision.collectAsState()
    val storage by app.downloads.storageRevision.collectAsState()
    val seed = remember(account) { Random.nextInt() }
    var lists by remember(account, offline) { mutableStateOf<SmartLists?>(null) }
    var localError by remember(account, offline) { mutableStateOf(false) }
    LaunchedEffect(account, offline, history, favorites, storage) {
        try {
            lists = app.smartLists(account, seed, refreshFavorites = false)
            localError = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            localError = true
        }
    }
    val library = connection.selectedLibraryId
    var arrivals by remember(account, library, offline, connection.libraryRevision) { mutableStateOf<Arrivals?>(null) }
    var failed by remember(account, library, offline, connection.libraryRevision) { mutableStateOf(false) }
    LaunchedEffect(account, library, offline, connection.libraryRevision) {
        if (offline || library == null || arrivals != null) return@LaunchedEffect
        try {
            val songs = app.browseLibraryTracks(account, library, 0u, 100u,
                NativeMusicFilter(order = FfiAudiofonyxMusicOrder.RECENTLY_ADDED)).first
            val albums = songs.mapNotNull { track -> track.albumId?.let { FfiMusicEntry(it, track.album.orEmpty()) } }
                .distinctBy { it.id }.take(3)
            arrivals = Arrivals(albums.ifEmpty { app.browseAlbumPage(account, library, 0u, 3u).first }, songs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }

    val episodes = lists?.recentEpisodes.orEmpty()
    val mix = lists?.entries?.get(SmartList.Mix).orEmpty()
    val pool = remember(lists, arrivals) {
        val own = lists?.entries.orEmpty()
        (own[SmartList.Mix].orEmpty() + own[SmartList.Rediscover].orEmpty() + own[SmartList.MostPlayed].orEmpty() +
            arrivals?.songs.orEmpty().shuffled(Random(seed))).distinctBy { it.id }
            .filter { it.releaseKind != "podcast" && it.playableSeconds() != null }
    }
    val current = playback.hasItem || playback.canResume
    val firstAlbum = arrivals?.albums?.firstOrNull()
    val visible = layout.filter { block ->
        when (block) {
            HomeBlock.Feature -> current || mix.isNotEmpty() || firstAlbum != null
            HomeBlock.Time -> pool.isNotEmpty()
            HomeBlock.Albums -> !offline
            HomeBlock.Recent, HomeBlock.MostPlayed, HomeBlock.Rediscover ->
                (block == HomeBlock.Recent && episodes.isNotEmpty()) ||
                    !lists?.entries?.get(shelfLists.getValue(block)).isNullOrEmpty()
        }
    }
    val overCover = visible.firstOrNull() == HomeBlock.Feature
    if (overCover) PageFrame(null, null, cover = true, back = null) else notices()
    if (localError) Notice(uiText(R.string.ui_browse_account_activity_error), error = true)
    if (visible.isEmpty()) {
        if (lists == null && !localError) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (offline) MenuRow(R.drawable.ic_car_download, uiText(R.string.ui_browse_view_downloads)) { open(LibrarySection.Downloads) }
        else MenuRow(R.drawable.ic_library, uiText(R.string.ui_browse_explore_library)) { open(LibrarySection.Songs) }
    }
    visible.forEach { block ->
        key(block) {
            when (block) {
                HomeBlock.Feature -> {
                    if (current) ContinueHero(playback, picture, playPause, openPlayer)
                    else SuggestionHero(app, account, covers, mix, firstAlbum, canPlay, play, openAlbum)
                    if (overCover) notices()
                }
                HomeBlock.Time -> TimePlan(app, account, covers, pool, canPlay, play)
                HomeBlock.Albums -> {
                    PageHeading(block.label, uiText(R.string.ui_browse_see_all)) { open(LibrarySection.Albums) }
                    val records = arrivals?.albums
                    when {
                        failed -> Notice(uiText(R.string.ui_browse_home_artwork_error), error = true)
                        records == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        records.isEmpty() -> MenuRow(R.drawable.ic_library, uiText(R.string.ui_browse_explore_library)) { open(LibrarySection.Songs) }
                        else -> CoverTrio(records) { album, modifier ->
                            SmallCover(app, account, covers, album.id, album.name, null, !connection.busy, modifier) { openAlbum(album) }
                        }
                    }
                }
                HomeBlock.Recent -> {
                    val recent = lists?.entries?.get(SmartList.Recent).orEmpty().take(4)
                    if (recent.isNotEmpty()) {
                        PageHeading(block.label, uiText(R.string.ui_browse_see_all)) { open(LibrarySection.History) }
                        recent.forEach { track ->
                            LibraryRow(R.drawable.ic_car_music, track.title, track.artist, enabled = canPlay,
                                artwork = { TrackThumbnail(app, account, track) }) { play(listOf(track), 0) }
                        }
                    }
                    if (episodes.isNotEmpty()) {
                        PageHeading(uiText(R.string.ui_browse_recent_podcasts), uiText(R.string.ui_browse_see_all)
                            .takeIf { !offline }) { open(LibrarySection.Podcasts) }
                        episodes.take(3).forEach { track ->
                            EpisodeRow(app, account, track, null, canPlay) { play(listOf(track), 0) }
                        }
                    }
                }
                HomeBlock.MostPlayed, HomeBlock.Rediscover -> {
                    val list = shelfLists.getValue(block)
                    PageHeading(block.label, uiText(R.string.ui_browse_see_all)) { openMix(list) }
                    CoverTrio(lists?.entries?.get(list).orEmpty().take(3)) { track, modifier ->
                        SmallCover(app, account, covers, app.artworkAlbumId(track), track.title, track.artist, canPlay, modifier) {
                            play(listOf(track), 0)
                        }
                    }
                }
            }
        }
    }
    HomeCustomize(account, layout) {
        layout = it
        app.saveHomeLayout(account, it)
    }
}

@Composable
private fun HeroText(title: String, detail: String?) {
    Text(title, Modifier.semantics { heading() }, fontSize = 38.sp, lineHeight = 39.sp, letterSpacing = (-1.5).sp,
        fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
    if (!detail.isNullOrBlank()) Text(detail, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** The record left half way, or the one playing now. */
@Composable
private fun ContinueHero(playback: PlaybackUiState, picture: ImageBitmap?, playPause: () -> Unit, openPlayer: () -> Unit) {
    val album = playback.album?.takeIf(String::isNotBlank)
    CoverHero(picture) {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = uiText(R.string.ui_open_player), onClick = openPlayer)) {
            HeroText(album ?: playback.title, listOfNotNull(playback.artist.takeIf(String::isNotBlank),
                when {
                    album == null -> null
                    playback.isPlaying -> playback.title
                    else -> stringResource(R.string.home_stopped_at, playback.title)
                }).joinToString(" · "))
        }
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            RoundPlay(58.dp, playback.connected, uiText(if (playback.isPlaying) R.string.ui_pause else R.string.ui_continue_playing),
                playback.isPlaying, playPause)
            if (playback.durationMs > 0) ThickProgress(playback.positionMs.toFloat() / playback.durationMs, Modifier.weight(1f))
        }
    }
}

/** With nothing to continue: the mix for you, or the last record to arrive. */
@Composable
private fun SuggestionHero(
    app: AudiofonyxApplication, account: SavedAudioAccount, covers: LruCache<String, ImageBitmap>,
    mix: List<FfiTrack>, album: FfiMusicEntry?, canPlay: Boolean,
    play: (List<FfiTrack>, Int) -> Unit, openAlbum: (FfiMusicEntry) -> Unit,
) {
    val personal = mix.isNotEmpty()
    val art = if (personal) mix.firstNotNullOfOrNull(app::artworkAlbumId) else album?.id
    CoverHero(rememberArtwork(app, account, art, covers, maxPixels = 800)) {
        if (personal) {
            HeroText(uiText(R.string.ui_browse_your_mix), songCount(mix.size))
            Row(Modifier.padding(top = 12.dp)) { RoundPlay(58.dp, canPlay, uiText(R.string.ui_play)) { play(mix, 0) } }
        } else if (album != null) {
            HeroText(album.name, stringResource(R.string.home_arrivals))
            Button(onClick = { openAlbum(album) }, Modifier.padding(top = 12.dp)) { Text(uiText(R.string.ui_browse_view_album)) }
        }
    }
}

/** An episode with its cover and how much of it is left. */
@Composable
internal fun EpisodeRow(
    app: AudiofonyxApplication, account: SavedAudioAccount, track: FfiTrack, note: String?, enabled: Boolean, click: () -> Unit,
) {
    val checkpoint = episodeCheckpoint(app, account, track)
    val duration = track.playableSeconds()?.let { (it * 1000).toLong() }
    val detail = when {
        checkpoint < 0 -> uiText(R.string.ui_played)
        checkpoint > 0 -> episodeProgressLabel(checkpoint, duration)
        else -> note
    }
    LibraryRow(R.drawable.ic_podcast, track.title,
        listOfNotNull(track.artist, detail).filter(String::isNotBlank).joinToString(" · "), enabled = enabled,
        artwork = {
            if (track.hasCover) TrackThumbnail(app, account, track)
            else CoverPicture(null, R.drawable.ic_podcast, Modifier.size(50.dp).clip(ButtonShape))
        }, onClick = click)
}

@Composable
internal fun episodeCheckpoint(app: AudiofonyxApplication, account: SavedAudioAccount, track: FfiTrack): Long {
    val checkpoint by produceState(0L, account, track.id) {
        value = withContext(Dispatchers.IO) {
            val current = app.savedPlayback(account)?.takeIf { it.currentTrack.id == track.id }?.positionMs ?: 0L
            LocalEpisodeProgress(app).checkpoint(account, track.id, current)
        }
    }
    return checkpoint
}

@Composable
private fun SmallCover(
    app: AudiofonyxApplication, account: SavedAudioAccount, cache: LruCache<String, ImageBitmap>, albumId: String?,
    title: String, artist: String?, enabled: Boolean, modifier: Modifier, click: () -> Unit,
) {
    Column(modifier.clip(SmallTileShape).clickable(enabled = enabled, onClick = click)) {
        AlbumCover(app, account, albumId, cache, Modifier.fillMaxWidth().clip(CoverShape), CarArtKind.Album)
        Text(title, Modifier.padding(top = 7.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!artist.isNullOrBlank()) Text(artist, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
