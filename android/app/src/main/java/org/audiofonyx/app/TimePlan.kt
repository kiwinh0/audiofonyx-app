package org.audiofonyx.app

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import android.util.LruCache
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiTrack
import kotlin.math.roundToInt

private const val SHORTEST = 10
private const val LONGEST = 120
private const val SPARE_SECONDS = 60.0

/** Songs from [pool], in its order, that together last as close to [minutes] as they can without passing it. */
internal fun songsForTime(pool: List<FfiTrack>, minutes: Int): List<FfiTrack> {
    var left = minutes * 60.0
    return buildList {
        for (track in pool) {
            val length = track.playableSeconds() ?: continue
            if (length > left) continue
            add(track)
            left -= length
            if (left < SPARE_SECONDS) break
        }
    }
}

internal fun FfiTrack.playableSeconds(): Double? = durationSeconds?.takeIf { it.isFinite() && it > 0 }

@Composable
internal fun timeLabel(minutes: Int): String =
    if (minutes >= 60 && minutes % 60 == 0) stringResource(R.string.home_hours, minutes / 60)
    else stringResource(R.string.home_minutes, minutes)

/** Asks how long there is to listen and puts together songs that fit. */
@Composable
internal fun TimePlan(
    app: AudiofonyxApplication, account: SavedAudioAccount, covers: LruCache<String, ImageBitmap>,
    pool: List<FfiTrack>, canPlay: Boolean, play: (List<FfiTrack>, Int) -> Unit,
) {
    var minutes by rememberSaveable { mutableIntStateOf(45) }
    val songs = remember(pool, minutes) { songsForTime(pool, minutes) }
    val colors = MaterialTheme.colorScheme
    val question = stringResource(R.string.home_time)
    val spoken = timeLabel(minutes)
    PageHeading(question)
    Text(stringResource(R.string.home_minutes, minutes), Modifier.fillMaxWidth(), fontSize = 58.sp, lineHeight = 60.sp,
        // Arabic letters are joined: tightening them hides part of the word.
        letterSpacing = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0.sp else (-3).sp,
        textAlign = TextAlign.Center, maxLines = 1, fontWeight = FontWeight.Bold)
    Slider(
        value = minutes.toFloat(), valueRange = SHORTEST.toFloat()..LONGEST.toFloat(),
        onValueChange = { minutes = (it / 5).roundToInt() * 5 },
        modifier = Modifier.semantics { contentDescription = question; stateDescription = spoken },
    )
    Row(Modifier.fillMaxWidth()) {
        Text(timeLabel(SHORTEST), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Text(timeLabel(LONGEST), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (songs.isEmpty()) {
        SettingHint(stringResource(R.string.home_time_empty))
        return
    }
    // Each cover is as wide as its song is long.
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp).height(64.dp).clip(RoundedCornerShape(20.dp)),
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        songs.take(12).forEach { track ->
            Box(Modifier.weight(track.playableSeconds()?.toFloat() ?: 1f).fillMaxHeight().clip(RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center) {
                val album = app.artworkAlbumId(track)
                CroppedCover(app, account, album ?: track.id.takeIf { track.hasCover }, covers,
                    if (album == null) CarArtKind.Track else CarArtKind.Album, Modifier.fillMaxSize(), 240)
            }
        }
    }
    songs.take(3).forEachIndexed { index, track ->
        LibraryRow(R.drawable.ic_car_music, track.title, track.artist, enabled = canPlay,
            artwork = { TrackThumbnail(app, account, track) }) { play(songs, index) }
    }
    val total = (songs.sumOf { it.playableSeconds() ?: 0.0 } / 60).roundToInt()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${songCount(songs.size)} · ${stringResource(R.string.home_minutes, total)}", Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Button(onClick = { play(songs, 0) }, enabled = canPlay) {
            Icon(painterResource(R.drawable.ic_play), null, Modifier.size(20.dp))
            Text(uiText(R.string.ui_play), Modifier.padding(start = 6.dp))
        }
    }
}
