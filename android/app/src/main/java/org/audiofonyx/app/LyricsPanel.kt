package org.audiofonyx.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import org.audiofonyx.core.FfiLyricLine
import org.audiofonyx.core.FfiTrack

internal class LyricReader(val list: LazyListState, val following: MutableState<Boolean>) {
    var lines by mutableStateOf<List<FfiLyricLine>?>(null)
}

@Composable
internal fun rememberLyricReader(): LyricReader {
    val list = rememberLazyListState()
    val following = rememberSaveable { mutableStateOf(true) }
    // Keep the text in memory only. Restore just the scroll position and follow mode.
    return remember(list, following) { LyricReader(list, following) }
}

@Composable
internal fun LyricsPanel(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    track: FfiTrack,
    state: PlaybackUiState,
    reader: LyricReader,
    positionMs: Long,
    seeking: Boolean,
    onSeek: (Long) -> Unit,
) {
    var retry by remember(account, track.id) { mutableIntStateOf(0) }
    var unavailable by remember(account, track.id) { mutableStateOf(false) }
    var failed by remember(account, track.id) { mutableStateOf(false) }
    LaunchedEffect(reader, retry) {
        if (reader.lines != null) return@LaunchedEffect
        unavailable = false
        failed = false
        try {
            reader.lines = app.lyrics(account, track)
            unavailable = reader.lines == null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val settings by app.appearance.state.collectAsState()
    val delayMs = settings.lyricDelayMs
    val entries = remember(reader.lines, delayMs) {
        if (delayMs == 0) reader.lines else reader.lines?.map { line ->
            line.copy(startMs = line.startMs?.let { (it.toLong() + delayMs).coerceAtLeast(0L).toULong() })
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ink = Mint
        when {
            failed -> TextButton(onClick = { retry++ }) { Text(uiText(R.string.ui_lyrics_load_failed)) }
            unavailable -> TextButton(onClick = { retry++ }) { Text(uiText(R.string.ui_lyrics_offline_missing)) }
            entries == null -> Text(uiText(R.string.ui_lyrics_loading), color = Color.White)
            entries.isEmpty() -> Text(uiText(R.string.ui_lyrics_unavailable), color = Color.White)
            else -> {
                val timed = remember(entries) { entries.any { it.startMs != null } }
                val compact = maxHeight < 280.dp || maxWidth < 320.dp
                // Wake at the next lyric boundary without polling the entire player UI.
                val advancing = timed && state.clockRunning && !seeking
                val rate = state.speed.takeIf { it.isFinite() && it > 0f }?.toDouble() ?: 1.0
                var elapsed by remember(state.sampledAtMs, advancing, positionMs, delayMs, rate) {
                    mutableLongStateOf(0L)
                }
                val position = (positionMs.coerceAtLeast(0) + elapsed).toULong()
                // Both providers deliver sorted timestamps. Select the last verse at or before playback.
                val current = if (timed) entries.binarySearch { line ->
                    if ((line.startMs ?: 0uL) <= position) -1 else 1
                }.let { -it - 2 } else -1
                LaunchedEffect(advancing, current, state.sampledAtMs, positionMs, delayMs, rate) {
                    if (!advancing) return@LaunchedEffect
                    val next = entries.getOrNull(current + 1)?.startMs?.toLong() ?: return@LaunchedEffect
                    val distance = next - positionMs
                    val wait = kotlin.math.ceil(distance / rate).toLong()
                    if (wait !in 1..550L) return@LaunchedEffect
                    val age = (android.os.SystemClock.elapsedRealtime() - state.sampledAtMs).coerceIn(0L, 550L)
                    kotlinx.coroutines.delay((wait - age).coerceAtLeast(0L))
                    elapsed = distance
                }
                var follow by reader.following
                val list = reader.list
                val dragging by list.interactionSource.collectIsDraggedAsState()
                LaunchedEffect(dragging) { if (timed && dragging) follow = false }
                val reduced = LocalReducedMotion.current
                LaunchedEffect(current, follow, maxHeight, maxWidth, reduced) {
                    if (timed && follow) {
                        val target = current.coerceAtLeast(0)
                        if (reduced || seeking || kotlin.math.abs(target - list.firstVisibleItemIndex) > 5) list.scrollToItem(target)
                        else list.animateScrollToItem(target)
                    }
                }
                val inset = if (timed) maxHeight * .35f else 16.dp
                val bottom = if (timed) maxOf(maxHeight * .65f, 64.dp) else 24.dp
                LazyColumn(Modifier.fillMaxSize(), state = list,
                    contentPadding = PaddingValues(top = inset, bottom = bottom)) {
                    itemsIndexed(entries) { index, line ->
                        val start = line.startMs?.toLong()
                        val action = if (state.canSeek && start != null && start in 0L until state.durationMs) {
                            Modifier.clickable(onClickLabel = uiText(R.string.ui_lyrics_play_line)) {
                                follow = true
                                onSeek(start)
                            }
                        } else Modifier
                        val color by animateColorAsState(when {
                            index == current -> ink
                            !timed || current < 0 -> Color.White
                            else -> Color.White.copy(alpha = .65f)
                        }, motion(65), label = uiText(R.string.ui_lyrics_active_line))
                        val highlight by animateColorAsState(
                            if (index == current) ink.copy(alpha = .10f) else Color.Transparent,
                            motion(85), label = uiText(R.string.ui_lyrics_line_background))
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clip(androidx.compose.material3.MaterialTheme.shapes.medium)
                            .background(Brush.horizontalGradient(listOf(highlight, Color.Transparent)))
                            .then(action).semantics { selected = index == current }
                            .padding(vertical = if (compact) 7.dp else 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (timed) {
                                val marker by animateColorAsState(
                                    if (current == index) ink else Color.Transparent, motion(85), label = uiText(R.string.ui_lyrics_guide))
                                Box(Modifier.width(4.dp).height(24.dp).background(marker, CircleShape))
                            }
                            Text(line.text, Modifier.weight(1f).padding(horizontal = 12.dp),
                                fontSize = if (compact) 21.sp else 26.sp,
                                lineHeight = if (compact) 28.sp else 35.sp,
                                fontWeight = if (timed) FontWeight.Bold else FontWeight.Medium, color = color)
                            if (!follow && start != null) Text(playbackTime(start),
                                color = color, fontSize = 12.sp)
                        }
                    }
                }
                if (timed && !follow) {
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Ink.copy(alpha = .95f))))
                        .padding(top = 12.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.Button(onClick = { follow = true }) { Text(uiText(R.string.ui_lyrics_follow)) }
                    }
                }
            }
        }
    }
}
