package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.core.FfiTrack

/** The colour of a band whose record has no cover. */
internal val PlainTint = androidx.compose.ui.graphics.Color(0xFF2B7F73)

private typealias CoverKey = Pair<CarArtKind, String>

private fun AudiofonyxApplication.coverKeys(tracks: List<FfiTrack>): List<CoverKey> = tracks.asSequence().mapNotNull { track ->
    artworkAlbumId(track)?.let { CarArtKind.Album to it } ?: track.id.takeIf { track.hasCover }?.let { CarArtKind.Track to it }
}.distinct().take(3).toList()

/** A list as a band in the colour of its first cover, with the covers it holds. */
@Composable
internal fun CollectionBand(
    app: AudiofonyxApplication, account: SavedAudioAccount, title: String, detail: String?, art: List<CoverKey>,
    cache: LruCache<String, ImageBitmap>, icon: Int, open: () -> Unit,
) {
    val first = art.firstOrNull()
    val picture = rememberArtwork(app, account, first?.second, cache, first?.first ?: CarArtKind.Album, 180)
    val tint by produceState<androidx.compose.ui.graphics.Color?>(null, picture) {
        value = picture?.let { withContext(Dispatchers.Default) { coverTint(it) } }
    }
    val base = MaterialTheme.colorScheme.surface
    val color by animateColorAsState(lerp(base, tint ?: PlainTint, if (isDarkTheme()) .52f else .26f), motion(300), label = "band")
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = color,
        contentColor = MaterialTheme.colorScheme.onBackground) {
        Row(Modifier.heightIn(min = 90.dp).padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onBackground.copy(alpha = .75f))
            }
            if (art.isEmpty()) IconTile(icon)
            else CoverFan(art.size) { index, modifier ->
                val (kind, id) = art[index]
                AlbumCover(app, account, id, cache, modifier, kind, 180)
            }
        }
    }
}

private data class BandContent(val detail: String?, val art: List<CoverKey>)

/** What every account has: its favorites, what is on the phone and what it has heard. */
@Composable
internal fun OwnBands(
    app: AudiofonyxApplication, account: SavedAudioAccount, cache: LruCache<String, ImageBitmap>, open: (LibrarySection) -> Unit,
) {
    val context = LocalContext.current
    val favoriteRevision by app.favoriteRevision.collectAsState()
    val storage by app.downloads.storageRevision.collectAsState()
    val plays by app.localListening.version.collectAsState()
    val favorites by produceState<BandContent?>(null, account, favoriteRevision) {
        value = try {
            val (tracks, next) = app.favoritePage(account, 0u, 100u)
            BandContent(songCount(tracks.size).let { if (next != null) "≥ $it" else it }, app.coverKeys(tracks))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val downloads by produceState<BandContent?>(null, account, storage) {
        value = withContext(Dispatchers.IO) {
            val inventory = app.downloadFiles.inventory(account)
            val size = android.text.format.Formatter.formatShortFileSize(context, inventory.space.used)
            BandContent("${songCount(inventory.saved.size)} · $size", app.coverKeys(inventory.saved.map { it.first }))
        }
    }
    val history by produceState<BandContent?>(null, account, plays) {
        value = withContext(Dispatchers.IO) { BandContent(null, app.coverKeys(app.localListening.history(account).map { it.track })) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf(LibrarySection.Favorites to favorites, LibrarySection.Downloads to downloads, LibrarySection.History to history)
            .forEach { (section, content) ->
                CollectionBand(app, account, section.label, content?.detail, content?.art.orEmpty(), cache, section.icon) { open(section) }
            }
    }
}
