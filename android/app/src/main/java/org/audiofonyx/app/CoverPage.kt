package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.audiofonyx.app.playback.CarArtKind

@Composable
internal fun CoverPicture(image: ImageBitmap?, placeholder: Int, modifier: Modifier) {
    Crossfade(image, modifier, animationSpec = motion(300), label = "cover") { picture ->
        if (picture != null) Image(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Ink, Lagoon))), contentAlignment = Alignment.Center) {
            Icon(painterResource(placeholder), null, Modifier.fillMaxSize(.3f), tint = Mint)
        }
    }
}

/** A cover that fills any box, cutting what is left over. */
@Composable
internal fun CroppedCover(
    app: AudiofonyxApplication, account: SavedAudioAccount, id: String?, cache: LruCache<String, ImageBitmap>,
    kind: CarArtKind, modifier: Modifier, maxPixels: Int = 400, artistName: String? = null,
) = CoverPicture(rememberArtwork(app, account, id, cache, kind, maxPixels, artistName), kind.placeholder, modifier)

/** The cover from edge to edge, melting into the page, with the words on its lower part. */
@Composable
internal fun CoverHero(image: ImageBitmap?, content: @Composable ColumnScope.() -> Unit) {
    val height = (LocalPageHeight.current * .72f).coerceIn(260.dp, 460.dp)
    Box(Modifier.fullBleed(PageMargin).fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.BottomStart) {
        CoverPicture(image, R.drawable.ic_library, Modifier.align(Alignment.TopCenter).fillMaxWidth().height(height)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val fade = Brush.verticalGradient(.38f to Color.Black, .96f to Color.Transparent)
                onDrawWithContent {
                    drawContent()
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
            })
        Column(Modifier.fillMaxWidth().padding(horizontal = PageMargin).padding(top = 120.dp), content = content)
    }
}

/** The page of a record, an artist or a list: its cover on top and a sheet that rises over it. */
@Composable
internal fun CoverPage(
    title: String, subtitle: String?, cover: @Composable (Modifier) -> Unit,
    link: Pair<String, () -> Unit>? = null, play: (@Composable () -> Unit)?, content: @Composable ColumnScope.() -> Unit,
) {
    val height: Dp = (LocalPageHeight.current * .55f).coerceIn(200.dp, 380.dp)
    Box(Modifier.fullBleed(PageMargin).fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(height).clipToBounds(), contentAlignment = Alignment.Center) {
            cover(Modifier.fillMaxWidth().wrapContentHeight(unbounded = true))
        }
        Surface(Modifier.fillMaxWidth().padding(top = height - 44.dp),
            shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxWidth().heightIn(min = LocalPageHeight.current - height + 44.dp)
                .padding(horizontal = PageMargin).padding(top = 20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(title, Modifier.semantics { heading() }, fontSize = 30.sp, lineHeight = 33.sp, letterSpacing = (-1).sp,
                            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (link != null) Text(link.first, Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = link.second).padding(vertical = 4.dp),
                            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!subtitle.isNullOrBlank()) Text(subtitle, Modifier.padding(top = 2.dp),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    play?.invoke()
                }
                content()
            }
        }
    }
}

private val FirstShape = RoundedCornerShape(18.dp, 6.dp, 6.dp, 18.dp)
private val MiddleShape = RoundedCornerShape(6.dp)
private val LastShape = RoundedCornerShape(6.dp, 18.dp, 18.dp, 6.dp)
internal val SingleShape = RoundedCornerShape(18.dp)

internal fun connectedShape(index: Int, count: Int) = when {
    count == 1 -> SingleShape
    index == 0 -> FirstShape
    index == count - 1 -> LastShape
    else -> MiddleShape
}

/** Actions of a page as one joined row that takes the whole width. */
@Composable
internal fun ConnectedActions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(3.dp), content = content)
}

@Composable
internal fun RowScope.ConnectedAction(
    icon: Int, label: String, index: Int, count: Int, enabled: Boolean = true, active: Boolean = false,
    named: Boolean = false, action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Button(onClick = action, enabled = enabled, shape = connectedShape(index, count),
        modifier = (if (named) Modifier.weight(1f) else Modifier.width(60.dp)).fillMaxHeight().heightIn(min = 48.dp)
            .semantics { contentDescription = label },
        colors = ButtonDefaults.buttonColors(if (active) colors.secondaryContainer else strongCard(),
            if (active) colors.onSecondaryContainer else colors.onSurface),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
        Icon(painterResource(icon), null, Modifier.size(22.dp))
        if (named) Text(label, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A cover with its name on it. */
@Composable
internal fun CoverTile(title: String, subtitle: String?, open: () -> Unit, modifier: Modifier = Modifier, artwork: @Composable (Modifier) -> Unit) {
    Surface(onClick = open, modifier = modifier, shape = TileShape, color = Ink) {
        Box {
            artwork(Modifier.fillMaxWidth())
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xD9040A10))))
                .padding(start = 13.dp, end = 13.dp, top = 44.dp, bottom = 11.dp)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!subtitle.isNullOrBlank()) Text(subtitle, color = Color(0xFFDBE6EA), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Three small covers side by side, never a strip to swipe. */
@Composable
internal fun <T> CoverTrio(items: List<T>, cell: @Composable (T, Modifier) -> Unit) {
    items.chunked(3).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { cell(it, Modifier.weight(1f)) }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Overlapping covers that show what a list holds. */
@Composable
internal fun CoverFan(count: Int, cover: @Composable (Int, Modifier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy((-34).dp)) {
        repeat(count.coerceAtMost(3)) { index -> cover(index, Modifier.size(62.dp).clip(RoundedCornerShape(15.dp))) }
    }
}
