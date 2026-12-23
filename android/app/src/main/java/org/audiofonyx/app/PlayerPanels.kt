package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.basicMarquee
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.app.playback.owns
import org.audiofonyx.core.FfiTrack

@Composable
private fun Modifier.scrollingTitle(): Modifier =
    if (LocalReducedMotion.current) this else basicMarquee(iterations = 2)

@Composable
internal fun MiniPlayer(
    state: PlaybackUiState,
    picture: ImageBitmap?,
    onOpen: () -> Unit,
    onPlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 4.dp,
    ) {
        Column(Modifier.background(Brush.horizontalGradient(listOf(
            LocalCoverTint.current.copy(alpha = .23f), Color.Transparent)))) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val expanded = maxWidth >= 400.dp
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).clickable(onClickLabel = uiText(R.string.ui_open_player), onClick = onOpen),
                        verticalAlignment = Alignment.CenterVertically) {
                        Crossfade(picture, modifier = Modifier.size(52.dp).clip(MaterialTheme.shapes.medium),
                            animationSpec = motion(280), label = uiText(R.string.ui_thumbnail)) { image ->
                            if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else Box(Modifier.fillMaxSize().background(Ink), contentAlignment = Alignment.Center) {
                                Image(painterResource(R.drawable.audiofonyx_wave), null, Modifier.fillMaxSize())
                            }
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(state.title, Modifier.scrollingTitle(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(state.artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (expanded) PlayerAction(R.drawable.ic_previous, uiText(R.string.ui_previous),
                        state.connected && state.hasPrevious, onClick = onPrevious)
                    PlayControl(state, compact = true, onClick = onPlayPause)
                    PlayerAction(R.drawable.ic_next, uiText(R.string.ui_next), state.connected && state.hasNext, onClick = onNext)
                }
            }
            if (state.durationMs > 0) {
                LinearProgressIndicator(
                    progress = { (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 5.dp).height(3.dp),
                    trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f),
                    drawStopIndicator = {},
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingDialog(
    state: PlaybackUiState,
    app: AudiofonyxApplication,
    account: SavedAudioAccount?,
    picture: ImageBitmap?,
    onDismiss: () -> Unit,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
    onQueueAction: (Int, QueueAction) -> Unit,
    onRepeat: () -> Unit,
    onShuffle: () -> Unit,
) {
    val next by app.upcoming.collectAsState()
    val upcoming = state.upcomingIndex(next)?.let { state.queue[it] }
    val source by app.playingSource.collectAsState()
    val appearance by app.appearance.state.collectAsState()
    val playing = source?.takeIf { it.mediaId == state.mediaId }
    val origin = state.resumeDetail ?: playing?.label
    val heading = when {
        state.error != null -> uiText(R.string.ui_no_audio)
        state.buffering -> uiText(R.string.ui_browse_loading).uppercase(AppUiText.locale())
        state.ended -> uiText(R.string.ui_queue_finished)
        state.isPlaying -> uiText(R.string.ui_now_playing)
        state.canResume -> uiText(R.string.ui_continue_playing).uppercase(AppUiText.locale())
        else -> uiText(R.string.ui_paused)
    }
    val duration = state.durationMs.coerceAtLeast(1L).toFloat()
    var showQueue by rememberSaveable(account?.credentialReference) { mutableStateOf(false) }
    var showSound by rememberSaveable(account?.credentialReference) { mutableStateOf(false) }
    var showLyrics by rememberSaveable(account?.credentialReference) { mutableStateOf(false) }
    var remaining by rememberSaveable(appearance.remaining) { mutableStateOf(appearance.remaining) }
    val reader = key(account?.credentialReference, state.track?.id) { rememberLyricReader() }
    var isSeeking by remember(account, state.currentIndex, state.track?.id, duration) { mutableStateOf(false) }
    val progress = remember(account, state.currentIndex, state.track?.id, duration) {
        SliderState(0f, 0, 0f..duration)
    }
    LaunchedEffect(progress, state.positionMs, isSeeking, state.canSeek, showQueue, showSound) {
        if (!state.canSeek || showQueue || showSound) isSeeking = false
        if (!isSeeking) progress.value = state.positionMs.toFloat().coerceIn(0f, duration)
    }
    Dialog(
        onDismissRequest = { if (showQueue) showQueue = false else if (showSound) showSound = false else if (showLyrics) showLyrics = false else onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize()) {
            if (showQueue) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    val covers = remember(account) { LruCache<String, ImageBitmap>(16) }
                    androidx.compose.runtime.CompositionLocalProvider(LocalTrackCovers provides covers) {
                        QueuePanel(state, app, account, { showQueue = false }, onQueueAction)
                    }
                }
            } else if (showSound && account != null) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlayerAction(R.drawable.ic_collapse, uiText(R.string.ui_back_to_player)) { showSound = false }
                        Text(uiText(R.string.ui_sound), style = MaterialTheme.typography.titleLarge)
                    }
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                        playing?.let { active ->
                            SectionHeading(uiText(R.string.ui_audio_playing))
                            SettingValue(uiText(R.string.ui_source), active.label)
                            active.format?.let { Text(it, Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = MaterialTheme.colorScheme.primary) }
                            state.track?.albumPosition()?.let { Text(it) }
                            SettingHint(uiText(R.string.ui_transcode_explanation))
                        }
                        SoundPreferences(app, account)
                    }
                }
            } else {
                val track = state.track?.takeIf { account?.owns(it) == true }
                MaterialTheme(colorScheme = darkColorScheme(
                    primary = Mint, onPrimary = Color(0xFF062C24),
                    onSurface = Color.White, onSurfaceVariant = Color(0xFFD4E4E6),
                    surface = Color(0xFF0F1925), secondaryContainer = Color(0xFF234640),
                )) {
                    val colors = MaterialTheme.colorScheme
                    val podcast = track?.releaseKind == "podcast"
                    val reading = !podcast && showLyrics && track != null && account != null
                    Box(Modifier.fillMaxSize().background(colors.surface)) {
                        Crossfade(picture, animationSpec = motion(650), label = uiText(R.string.ui_record_artwork)) { image ->
                            if (image != null) Image(image, null, Modifier.fillMaxSize().blur(64.dp),
                                contentScale = ContentScale.Crop, alpha = .38f)
                        }
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(
                            LocalCoverTint.current.copy(alpha = .18f), Color(0xBF0D1726), Color(0xF5101926)))))
                        Column(Modifier.align(Alignment.Center).widthIn(max = 1080.dp).fillMaxSize()
                            .safeDrawingPadding().padding(horizontal = 20.dp, vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Row(Modifier.widthIn(max = 960.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                PlayerAction(R.drawable.ic_collapse, if (reading) uiText(R.string.ui_view_artwork) else uiText(R.string.ui_back_to_library)) {
                                    if (reading) showLyrics = false else onDismiss()
                                }
                                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(if (reading) state.title else heading, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge, letterSpacing = if (reading) 0.sp else 2.sp,
                                        color = Color.White)
                                    val detail = if (reading) state.artist else origin
                                    if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall,
                                        color = if (reading) colors.onSurfaceVariant else Mint,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Box(Modifier.size(48.dp)) {
                                    if (reading && reader.lines?.firstOrNull()?.startMs != null) {
                                        LyricTimingMenu(app.appearance, appearance)
                                    } else if (!podcast && account != null && track != null && state.hasItem) {
                                        CurrentTrackFavorite(app, account, track)
                                    }
                                }
                            }
                            val position = if (isSeeking) progress.value.toLong() else state.positionMs
                            val visual: @Composable () -> Unit = {
                                Crossfade(reading, modifier = Modifier.fillMaxSize(),
                                    animationSpec = motion(320), label = uiText(R.string.ui_artwork_lyrics)) { lyrics ->
                                    if (lyrics && track != null && account != null) {
                                        key(account, track.id) {
                                            LyricsPanel(app, account, track, state, reader, position, isSeeking, onSeek)
                                        }
                                    } else PlayerArt(picture, state.isPlaying)
                                }
                            }
                            val deck: @Composable () -> Unit = {
                                if (!reading) {
                                    Text(state.title, Modifier.fillMaxWidth().scrollingTitle(),
                                        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                                        color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                    val credit = listOfNotNull(state.artist.takeIf(String::isNotBlank),
                                        state.album?.takeIf(String::isNotBlank)).distinct().joinToString(" · ")
                                    Text(credit, Modifier.fillMaxWidth().padding(top = 3.dp).scrollingTitle(),
                                        style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                    if (appearance.audioSummary) playing?.format?.let { format ->
                                        Text(format, Modifier.fillMaxWidth().clickable(onClickLabel = uiText(R.string.ui_audio_info)) { showSound = true }
                                            .padding(vertical = 6.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = Mint, style = MaterialTheme.typography.labelMedium,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Slider(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .semantics { contentDescription = uiText(R.string.ui_playback_position) },
                                    state = progress,
                                    onValueChange = {
                                        isSeeking = true
                                        progress.value = it
                                    },
                                    onValueChangeFinished = {
                                        onSeek(progress.value.toLong())
                                        isSeeking = false
                                    },
                                    enabled = state.canSeek && state.durationMs > 0,
                                )
                                val clock = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(playbackTime(position), Modifier.weight(1f), style = clock,
                                        color = if (isSeeking) Mint else colors.onSurfaceVariant)
                                    if (state.durationMs > 0) {
                                        Text(if (remaining) "−" + playbackTime(state.durationMs - position)
                                            else playbackTime(state.durationMs),
                                            Modifier.clip(CircleShape).clickable(onClickLabel = if (remaining)
                                                uiText(R.string.ui_show_duration) else uiText(R.string.ui_show_remaining)) { remaining = !remaining }
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            style = clock, color = if (remaining) Mint else colors.onSurfaceVariant)
                                    }
                                }
                                if (podcast) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceEvenly) {
                                        androidx.compose.material3.TextButton(enabled = state.canSeek,
                                            onClick = { onSeek((position - 15000).coerceAtLeast(0)) }) { Text("−15 s") }
                                        PlayControl(state, compact = false, onClick = onPlayPause)
                                        androidx.compose.material3.TextButton(enabled = state.canSeek && state.durationMs > 0,
                                            onClick = { onSeek((position + 30000).coerceAtMost(state.durationMs)) }) { Text("+30 s") }
                                    }
                                } else TransportControls(state, onPrevious, onPlayPause, onNext, onShuffle, onRepeat)
                                Row(Modifier.fillMaxWidth().padding(top = 10.dp)
                                    .clip(MaterialTheme.shapes.extraLarge).background(Color.White.copy(alpha = .07f)),
                                    horizontalArrangement = Arrangement.SpaceEvenly) {
                                    if (podcast) {
                                        Box {
                                            var expanded by remember(track.id) { mutableStateOf(false) }
                                            androidx.compose.material3.TextButton(onClick = { expanded = true }) {
                                                Text(state.speed.speedLabel(), color = Mint, fontWeight = FontWeight.Bold)
                                            }
                                            androidx.compose.material3.DropdownMenu(expanded, { expanded = false }) {
                                                podcastSpeeds.forEach { speed ->
                                                    androidx.compose.material3.DropdownMenuItem(
                                                        text = { Text(speed.speedLabel() + if (state.speed == speed) "  ✓" else "") },
                                                        onClick = { expanded = false; onSpeed(speed) })
                                                }
                                            }
                                        }
                                    } else PlayerAction(R.drawable.ic_lyrics, if (reading) uiText(R.string.ui_view_artwork) else uiText(R.string.ui_view_lyrics),
                                        enabled = track != null, active = reading) { showLyrics = !showLyrics }
                                    PlayerAction(R.drawable.ic_sound, uiText(R.string.ui_sound_settings), enabled = account != null) { showSound = true }
                                    PlayerAction(R.drawable.ic_car_playlist, uiText(R.string.ui_playback_queue)) { showQueue = true }
                                }
                                if (appearance.upcoming && upcoming != null && !reading && state.error == null) {
                                    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                                        .clickable(onClickLabel = uiText(R.string.ui_open_queue)) { showQueue = true }
                                        .padding(horizontal = 16.dp, vertical = 10.dp)) {
                                        Text(uiText(R.string.ui_up_next), style = MaterialTheme.typography.labelSmall, color = Mint)
                                        Text(listOf(upcoming.title, upcoming.details).filter(String::isNotBlank).joinToString(" · "),
                                            style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                state.error?.let { Text(it, color = colors.error) }
                            }
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                if (maxWidth >= 560.dp && (maxWidth > maxHeight || maxWidth >= 840.dp)) {
                                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                        Box(Modifier.weight(1f).fillMaxHeight()) { visual() }
                                        Column(Modifier.weight(1.12f).verticalScroll(rememberScrollState())) { deck() }
                                    }
                                } else {
                                    val limit = maxHeight * (if (reading) .48f else .58f)
                                    Column(Modifier.widthIn(max = 520.dp).fillMaxSize()) {
                                        Box(Modifier.weight(1f).fillMaxWidth()) { visual() }
                                        Column(Modifier.fillMaxWidth().heightIn(max = limit)
                                            .verticalScroll(rememberScrollState())) { deck() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CurrentTrackFavorite(app: AudiofonyxApplication, account: SavedAudioAccount, track: FfiTrack) {
    val connection by app.connection.collectAsState()
    if (connection.account != account || connection.offlineOnly) return
    val revision by app.favoriteRevision.collectAsState()
    val scope = rememberCoroutineScope()
    var favorite by remember(account, track) { mutableStateOf<Boolean?>(null) }
    var saving by remember(account, track) { mutableStateOf(false) }
    var failed by remember(account, track) { mutableStateOf(false) }
    LaunchedEffect(account, track, revision) {
        favorite = try {
            app.trackFavorite(account, track)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            favorite
        }
    }
    val current = favorite
    if (current != null) {
        IconButton(
            enabled = !saving,
            onClick = {
                saving = true
                failed = false
                scope.launch {
                    try {
                        app.setTrackFavorite(account, track, !current)
                        favorite = !current
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        saving = false
                    }
                }
            },
        ) {
            Icon(painterResource(if (current) R.drawable.ic_car_favorite else R.drawable.ic_heart_outline),
                stringResource(if (current) R.string.car_remove_favorite else R.string.car_add_favorite),
                tint = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        }
    }
    LaunchedEffect(failed) {
        if (failed) android.widget.Toast.makeText(app, uiText(R.string.ui_favorite_update_failed), android.widget.Toast.LENGTH_SHORT).show()
    }
}

internal fun playbackTime(milliseconds: Long): String {
    val seconds = milliseconds.coerceAtLeast(0) / 1_000
    val minutes = seconds / 60
    val remainder = (seconds % 60).toString().padStart(2, '0')
    return if (minutes < 60) "$minutes:$remainder" else
        "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$remainder"
}

@Composable
private fun PlayerArt(picture: ImageBitmap?, playing: Boolean) {
    val scale by androidx.compose.animation.core.animateFloatAsState(
        if (playing || LocalReducedMotion.current) 1f else .92f, motion(300), label = uiText(R.string.ui_artwork_paused))
    BoxWithConstraints(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        val size = minOf(maxWidth, maxHeight, 420.dp)
        val shape = MaterialTheme.shapes.extraLarge
        Box(Modifier.size(size).graphicsLayer { scaleX = scale; scaleY = scale }
            .shadow(20.dp, shape).clip(shape).background(Ink)) {
            Crossfade(picture, animationSpec = motion(380), label = uiText(R.string.ui_artwork)) { image ->
                if (image == null) Image(painterResource(R.drawable.audiofonyx_wave), null, Modifier.fillMaxSize())
                else Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
    }
}
