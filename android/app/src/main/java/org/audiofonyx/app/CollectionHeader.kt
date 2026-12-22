package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.audiofonyx.core.FfiTrack

@Composable
internal fun CollectionHeader(
    category: String,
    title: String,
    artwork: @Composable (Modifier) -> Unit,
    artworkShape: Shape = MaterialTheme.shapes.large,
    action: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 10.dp)
        .clip(MaterialTheme.shapes.extraLarge)
        .background(Brush.linearGradient(listOf(Ink, Lagoon)))) {
        val fontScale = LocalDensity.current.fontScale
        val compact = maxWidth < 350.dp || fontScale >= 1.3f
        val stacked = maxWidth < 300.dp || (maxWidth < 420.dp && fontScale >= 1.3f)
        val cover: @Composable () -> Unit = {
            artwork(Modifier.size(if (compact) 76.dp else 104.dp)
                .shadow(10.dp, artworkShape).clip(artworkShape))
        }
        if (stacked) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cover()
                CollectionText(category, title, compact, action)
            }
        } else Row(Modifier.fillMaxWidth().padding(if (compact) 14.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 18.dp)) {
            cover()
            CollectionText(category, title, compact, action, Modifier.weight(1f))
        }
    }
}

@Composable
private fun CollectionText(
    category: String,
    title: String,
    compact: Boolean,
    action: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(category, style = MaterialTheme.typography.labelSmall,
            letterSpacing = 1.4.sp, color = Mint)
        Text(title, style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis)
        action?.invoke()
    }
}

internal fun songCount(size: Int) = if (size == 1) uiText(R.string.ui_one_song) else uiText(R.string.ui_song_count, size)

@Composable
internal fun FavoritesLibrary(
    app: AudiofonyxApplication, account: SavedAudioAccount, tracks: List<FfiTrack>, more: (() -> Unit)?,
    canPlay: Boolean, play: (List<FfiTrack>, Int) -> Unit, single: (FfiTrack) -> Unit,
    enqueue: (FfiTrack, Boolean) -> Unit,
) {
    if (tracks.isNotEmpty()) {
        val covers = remember(account) { LruCache<String, ImageBitmap>(4) }
        val artwork = remember(tracks) { tracks.asSequence().mapNotNull(app::artworkAlbumId).distinct().take(4).toList() }
        CollectionHeader("FAVORITOS", if (more != null) "≥ ${songCount(tracks.size)}" else songCount(tracks.size),
            artwork = { modifier ->
                Box(modifier.background(Color(0xFF235553)), contentAlignment = Alignment.Center) {
                    when {
                        artwork.size == 4 -> Column {
                            artwork.chunked(2).forEach { pair ->
                                Row(Modifier.weight(1f)) {
                                    pair.forEach { id -> AlbumCover(app, account, id, covers, Modifier.weight(1f)) }
                                }
                            }
                        }
                        artwork.isNotEmpty() -> AlbumCover(app, account, artwork.first(), covers, Modifier.fillMaxSize())
                        else -> Icon(painterResource(R.drawable.ic_car_favorite), null, Modifier.size(40.dp), Mint)
                    }
                }
            },
            action = {
                Button(onClick = { play(tracks, 0) }, enabled = canPlay,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Mint, contentColor = Color(0xFF10243B))) {
                    Icon(painterResource(R.drawable.ic_play), null, Modifier.size(18.dp))
                    Text(uiText(R.string.ui_listen), Modifier.padding(start = 4.dp))
                }
            })
    }
    TrackPage(tracks, more, canPlay, single, enqueue)
}

internal fun discCount(size: Int) = if (size == 1) "1 disco" else uiText(R.string.ui_disc_count, size)

@Composable
internal fun DiscNavigation(tracks: List<FfiTrack>, list: LazyListState, headerItems: Int = 0) {
    val discs = remember(tracks) { albumDiscs(tracks) }
    if (discs.size < 2) return
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val current by remember(list, discs, headerItems) {
        derivedStateOf {
            val first = (list.firstVisibleItemIndex - headerItems).coerceAtLeast(0)
            if (list.canScrollBackward && !list.canScrollForward) discs.last().number
            else discs.lastOrNull { it.first <= first }?.number
        }
    }
    LazyRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(discs, key = { it.number.toLong() }) { disc ->
            val title = uiText(R.string.ui_disc_number, disc.number)
            FilterChip(
                selected = current == disc.number,
                onClick = { scope.launch { list.revealItem(headerItems + disc.first, reduced) } },
                label = { Text(listOfNotNull(title, disc.durationMs?.let(::playbackTime)).joinToString(" · ")) },
                modifier = Modifier.semantics { contentDescription = uiText(R.string.ui_jump_disc, disc.number, disc.detail()) },
            )
        }
    }
}

/** One cover treatment, typography and compact layout for albums and shows. */
@Composable
internal fun CollectionTile(
    title: String, subtitle: String?, compact: Boolean, open: () -> Unit,
    artwork: @Composable (Modifier) -> Unit,
) {
    val shape = if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large
    val labels: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, minLines = if (compact) 1 else 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall)
            if (!subtitle.isNullOrBlank()) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    Surface(onClick = open, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        if (compact) {
            Row(Modifier.fillMaxWidth().padding(6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                artwork(Modifier.size(60.dp).clip(shape))
                labels(Modifier.weight(1f))
            }
        } else {
            Column {
                artwork(Modifier.fillMaxWidth().clip(shape))
                labels(Modifier.fillMaxWidth().padding(12.dp))
            }
        }
    }
}

@Composable
internal fun CollectionToolbar(
    title: String, count: Int, description: String, compact: Boolean,
    more: Boolean = false, changeView: (Boolean) -> Unit, actions: (@Composable () -> Unit)? = null,
) {
    val titleBlock: @Composable RowScope.() -> Unit = {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f, fill = false).semantics { heading() },
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics { contentDescription = description }) {
                Text(count.toString() + if (more) "+" else "",
                    Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
    val views: @Composable () -> Unit = {
        PlayerAction(R.drawable.ic_grid, uiText(R.string.ui_grid_view), active = !compact) { changeView(false) }
        PlayerAction(R.drawable.ic_car_playlist, uiText(R.string.ui_list_view), active = compact) { changeView(true) }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val split = actions != null && (maxWidth < 370.dp || LocalDensity.current.fontScale > 1.15f)
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                titleBlock()
                if (!split) {
                    views()
                    actions?.invoke()
                }
            }
            if (split) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                views()
                Spacer(Modifier.weight(1f))
                actions()
            }
        }
    }
}

@Composable
internal fun CollectionPlayback(summary: String, label: String, enabled: Boolean, play: (() -> Unit)?) {
    if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.bodyMedium, color = Mint)
    if (play != null) FilledTonalButton(onClick = play, enabled = enabled,
        contentPadding = PaddingValues(horizontal = 12.dp)) {
        Icon(painterResource(R.drawable.ic_play), null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}
