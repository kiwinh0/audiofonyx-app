package org.audiofonyx.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.width
import android.util.LruCache
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.app.playback.DownloadFailure
import org.audiofonyx.app.playback.DownloadStatus
import org.audiofonyx.app.playback.isInProgress
import org.audiofonyx.app.playback.owns

internal val LocalTrackCovers = compositionLocalOf<LruCache<String, ImageBitmap>?> { null }

@Composable
internal fun TrackThumbnail(app: AudiofonyxApplication, account: SavedAudioAccount, track: FfiTrack) {
    val cache = LocalTrackCovers.current ?: return
    val album = app.artworkAlbumId(track)
    AlbumCover(app, account, album ?: track.id.takeIf { track.hasCover }, cache,
        Modifier.size(50.dp).clip(RoundedCornerShape(13.dp)),
        if (album == null) CarArtKind.Track else CarArtKind.Album, maxPixels = 160)
}

/** Says why when it is known, and falls back to the general message. */
internal fun downloadFailureText(reason: DownloadFailure, general: Int): String = uiText(when (reason) {
    DownloadFailure.Space -> R.string.ui_download_failed_space
    DownloadFailure.Network -> R.string.ui_download_failed_network
    DownloadFailure.Server -> R.string.ui_download_failed_server
    DownloadFailure.Unknown -> general
})

@Composable
internal fun TrackActions(
    track: FfiTrack,
    canEditQueue: Boolean,
    onPlay: (FfiTrack) -> Unit,
    onQueue: (FfiTrack, Boolean) -> Unit,
    albumOrder: Boolean = false,
    playlistPosition: Int? = null,
    albumArtist: String? = null,
) {
    var choosePlaylist by remember(track.serverId, track.accountId, track.id) { mutableStateOf(false) }
    var menuOpen by remember(track.serverId, track.accountId, track.id) { mutableStateOf(false) }
    val local = LocalListeningAccount.current?.takeIf { (_, account) -> account.owns(track) }
    val download = if (local != null) {
        val (app, account) = local
        val states by app.downloads.status.collectAsState()
        val active = states[account.accountId to track.id]
        val localFile by produceState(false, account, track.id, active) {
            value = withContext(Dispatchers.IO) { app.downloadFiles.audio(account, track) != null }
        }
        active ?: if (localFile) DownloadStatus.Complete else null
    } else null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (albumOrder) Text(track.trackNumber?.takeIf { it > 0u }?.toString().orEmpty(), Modifier.width(30.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else if (local != null) Box(Modifier.clickable(onClickLabel = uiText(R.string.ui_play_named, track.title)) { onPlay(track) }) {
            TrackThumbnail(local.first, local.second, track)
        }
        Column(Modifier.weight(1f).clickable(onClickLabel = uiText(R.string.ui_play)) { onPlay(track) }
            .padding(horizontal = if (albumOrder) 0.dp else 12.dp, vertical = 11.dp)) {
            Text(track.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val position = if (albumOrder) track.discNumber?.takeIf { it > 1u }?.let { uiText(R.string.ui_disc_number, it) } else playlistPosition?.let { uiText(R.string.ui_track_number, it) }
            val details = listOfNotNull(position, track.artist.takeUnless { albumArtist != null && it == albumArtist }, track.album.takeUnless { albumOrder }).joinToString(" · ")
            if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when (download) {
                DownloadStatus.Queued -> Text(uiText(R.string.ui_download_queued))
                DownloadStatus.WaitingForWifi -> Text(uiText(R.string.ui_download_waiting_wifi))
                DownloadStatus.QualityUnavailable -> Text(uiText(R.string.ui_download_unsupported_quality))
                DownloadStatus.Paused -> Text(uiText(R.string.ui_download_paused))
                is DownloadStatus.Running -> Text(download.percent?.let { uiText(R.string.ui_download_percent, it) } ?: uiText(R.string.ui_downloading))
                DownloadStatus.Complete -> Text(uiText(R.string.ui_download_available), style = MaterialTheme.typography.labelSmall)
                is DownloadStatus.Failed -> Text(downloadFailureText(download.reason, R.string.ui_download_failed), color = MaterialTheme.colorScheme.error)
                null -> Unit
            }
        }
        if (albumOrder) track.playableSeconds()?.let {
            Text(playbackTime((it * 1000).toLong()), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (canEditQueue || local != null) {
            Box {
                PlayerAction(R.drawable.ic_more, uiText(R.string.ui_track_options, track.title)) { menuOpen = true }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    if (canEditQueue) {
                        DropdownMenuItem(text = { Text(uiText(R.string.ui_play_next)) }, onClick = {
                            menuOpen = false
                            onQueue(track, true)
                        })
                        DropdownMenuItem(text = { Text(uiText(R.string.ui_add_to_queue)) }, onClick = {
                            menuOpen = false
                            onQueue(track, false)
                        })
                    }
                    if (local != null && local.first.canManagePlaylists(local.second)) {
                        DropdownMenuItem(text = { Text(uiText(R.string.ui_add_to_playlist)) }, onClick = {
                            menuOpen = false
                            choosePlaylist = true
                        })
                    }
                    if (local != null && download != DownloadStatus.Complete) {
                        val (app, account) = local
                        val label = when (download) {
                            DownloadStatus.Queued, DownloadStatus.WaitingForWifi, is DownloadStatus.Running -> uiText(R.string.ui_pause_download)
                            is DownloadStatus.Failed, DownloadStatus.QualityUnavailable, DownloadStatus.Paused -> uiText(R.string.ui_resume_download)
                            else -> uiText(R.string.ui_download)
                        }
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            menuOpen = false
                            if (download.isInProgress()) app.downloads.cancel(account, track)
                            else app.downloads.start(account, track)
                        })
                    }
                }
            }
        }
    }
    if (choosePlaylist && local != null) {
        ChoosePlaylistDialog(local.first, local.second, track) { choosePlaylist = false }
    }
}

internal fun FfiTrack.albumPosition(): String? {
    val number = trackNumber?.takeIf { it > 0u }?.toString()?.padStart(2, '0') ?: return null
    val disc = discNumber?.takeIf { it > 0u } ?: return uiText(R.string.ui_track_number_named, number)
    return uiText(R.string.ui_disc_and_number, disc, number)
}
