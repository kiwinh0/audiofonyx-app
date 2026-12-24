package org.audiofonyx.app

import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.produceState
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.graphics.Color
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiAudiofonyxCatalogAlbum
import org.audiofonyx.core.FfiAudiofonyxCatalogArtist
import org.audiofonyx.core.FfiAudiofonyxCatalogMembership
import org.audiofonyx.core.FfiAudiofonyxCatalogTrack
import org.audiofonyx.core.FfiAudiofonyxMusicRequest
import org.audiofonyx.core.FfiAudiofonyxNotification
import org.audiofonyx.core.FfiMusicEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal enum class CommunityPage(@StringRes val title: Int) {
    Discover(R.string.community_discover),
    Requests(R.string.community_requests),
    Notifications(R.string.community_notifications),
}

private enum class DiscoveryKind(@StringRes val title: Int, val icon: Int) {
    Songs(R.string.browse_songs, R.drawable.ic_car_music), Albums(R.string.browse_albums, R.drawable.ic_library),
    Artists(R.string.community_artists, R.drawable.ic_car_artist),
}

internal data class MusicRequestDraft(
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val duration: ULong = 0uL,
)

internal val MusicRequestDraftSaver = listSaver<MusicRequestDraft?, String>(
    // An empty list would not be saved, and a closed form would open again.
    save = { draft -> draft?.let { listOf(it.title, it.artist, it.album, it.duration.toString()) } ?: listOf("") },
    restore = { saved ->
        if (saved.size < 4) null else MusicRequestDraft(saved[0], saved[1], saved[2], saved[3].toULong())
    },
)

/** The two halves of Discover, grouped like the other tabs. */
@Composable
internal fun CommunityNavigation(selected: CommunityPage, open: (CommunityPage) -> Unit) = ConnectedTabs(listOf(
    TabItem(CommunityPage.Discover, stringResource(R.string.nav_catalog), R.drawable.ic_discover),
    TabItem(CommunityPage.Requests, stringResource(CommunityPage.Requests.title), R.drawable.ic_car_recent),
), selected, select = open)

/** A cover of the public catalogue. The colours of the app stand in while it loads or when there is none. */
@Composable
internal fun CatalogCover(url: String?, icon: Int, modifier: Modifier, maxPixels: Int = 400) {
    val (app, account) = LocalListeningAccount.current ?: return
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, account, url) {
        value = try {
            url?.let { address ->
                app.catalogArtworkBytes(account, address)?.let { withContext(Dispatchers.Default) { decodeCover(it, maxPixels) } }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    CoverPicture(image, icon, modifier)
}

@Composable
private fun CatalogRow(title: String, subtitle: String?, art: String?, icon: Int, owned: Boolean, action: String,
    request: Boolean = false, press: () -> Unit) {
    LibraryRow(icon, title, subtitle, artwork = { CatalogCover(art, icon, Modifier.size(52.dp).clip(ButtonShape), 200) }, trailing = {
        if (owned) Text(stringResource(R.string.community_in_library), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelMedium)
        else Box(Modifier.size(48.dp).clip(ButtonShape).background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable(role = Role.Button, onClickLabel = action, onClick = press).semantics { contentDescription = "$action: $title" },
            contentAlignment = Alignment.Center) {
            Icon(painterResource(if (request) R.drawable.ic_add else R.drawable.ic_search), null, Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }, onClick = { if (!owned) press() })
}

@Composable
internal fun NativeCommunity(
    app: AudiofonyxApplication, account: SavedAudioAccount, page: CommunityPage,
    requestDraft: MusicRequestDraft?,
    request: (MusicRequestDraft) -> Unit, openAlbum: (FfiMusicEntry) -> Unit,
) = key(account, page) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (page) {
            CommunityPage.Discover -> NativeDiscovery(app, account, request)
            CommunityPage.Requests -> NativeMusicRequests(app, account, requestDraft)
            CommunityPage.Notifications -> NativeNotifications(app, account, openAlbum)
        }
    }
}

private data class DiscoveryRows(
    val tracks: List<FfiAudiofonyxCatalogTrack>, val albums: List<FfiAudiofonyxCatalogAlbum>,
    val artists: List<FfiAudiofonyxCatalogArtist>, val membership: FfiAudiofonyxCatalogMembership? = null,
    val partial: List<String> = emptyList(), val stale: List<String> = emptyList(),
)

@Composable
private fun NativeDiscovery(
    app: AudiofonyxApplication, account: SavedAudioAccount, requestTrack: (MusicRequestDraft) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var kind by remember { mutableStateOf(DiscoveryKind.Songs) }
    var rows by remember { mutableStateOf<DiscoveryRows?>(null) }
    var failure by remember { mutableStateOf<Exception?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(account, submitted, revision) {
        loading = true
        rows = null
        failure = null
        try {
            rows = if (submitted.isBlank()) {
                app.nativeDiscover(account, 12u).let {
                    DiscoveryRows(it.topTracks, it.topAlbums, it.topArtists, it.libraryMembership, it.partial, it.stale)
                }
            } else {
                app.nativeCatalogSearch(account, submitted, 24u).let {
                    DiscoveryRows(it.tracks, it.albums, it.artists, partial = it.partial, stale = it.stale)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            failure = problem
        } finally {
            loading = false
        }
    }
    fun search(term: String) {
        query = term
        submitted = term.trim()
        rows = null
        loading = true
        revision++
    }
    FindField(query, stringResource(R.string.community_catalog_search), {
        query = it.take(200)
        if (it.isEmpty() && submitted.isNotEmpty()) search("")
    }) { if (query.isNotBlank()) search(query) }
    if (submitted.isNotBlank()) PageFrame(stringResource(R.string.community_results, submitted),
        stringResource(R.string.community_back_trending)) { search("") }
    BackHandler(submitted.isNotBlank()) { search("") }
    if (loading) Notice(stringResource(R.string.browse_detail_loading), busy = true)
    failure?.let { CommunityFailure(it) { revision++ } }
    val data = rows ?: return
    val leading = data.albums.firstOrNull().takeIf { submitted.isEmpty() }
    if (leading != null) CatalogHero(leading, leading.id in data.membership?.albums.orEmpty()) {
        kind = DiscoveryKind.Songs
        search(listOf(leading.artist, leading.title).filter(String::isNotBlank).joinToString(" "))
    }
    if (submitted.isEmpty()) PageHeading(stringResource(R.string.community_trending))
    ConnectedTabs(DiscoveryKind.entries.map { TabItem(it, stringResource(it.title), it.icon) }, kind) { kind = it }
    val category = when (kind) {
        DiscoveryKind.Songs -> "tracks"
        DiscoveryKind.Albums -> "albums"
        DiscoveryKind.Artists -> "artists"
    }
    if (category in data.partial) Notice(stringResource(R.string.community_catalog_partial))
    if (category in data.stale) Notice(stringResource(R.string.community_catalog_stale))
    val nothing = when (kind) {
        DiscoveryKind.Songs -> data.tracks.isEmpty()
        DiscoveryKind.Albums -> data.albums.isEmpty()
        DiscoveryKind.Artists -> data.artists.isEmpty()
    }
    if (nothing && category !in data.partial) Notice(stringResource(R.string.community_catalog_empty))
    when (kind) {
        DiscoveryKind.Songs -> {
            val owned = remember(data.membership) { data.membership?.tracks?.toHashSet() }
            data.tracks.distinctBy { it.id }.forEach { track ->
                key(track.id) {
                    CatalogRow(track.title, listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · "),
                        track.artworkUrl, R.drawable.ic_car_music, owned?.contains(track.id) == true,
                        stringResource(R.string.community_request_track), request = true) {
                        requestTrack(MusicRequestDraft(track.title, track.artist, track.album, track.durationMs))
                    }
                }
            }
        }
        DiscoveryKind.Albums -> {
            val owned = remember(data.membership) { data.membership?.albums?.toHashSet() }
            data.albums.distinctBy { it.id }.forEach { album ->
                key(album.id) {
                    val info = listOfNotNull(album.artist.takeIf(String::isNotBlank), album.year,
                        pluralStringResource(R.plurals.browse_song_count, album.trackCount.toInt(), album.trackCount.toInt()))
                    CatalogRow(album.title, info.joinToString(" · "), album.artworkUrl, R.drawable.ic_library,
                        owned?.contains(album.id) == true, stringResource(R.string.community_find_songs)) {
                        kind = DiscoveryKind.Songs
                        search(listOf(album.artist, album.title).filter(String::isNotBlank).joinToString(" "))
                    }
                }
            }
        }
        DiscoveryKind.Artists -> {
            val owned = remember(data.membership) { data.membership?.artists?.toHashSet() }
            data.artists.distinctBy { it.id }.forEach { artist ->
                key(artist.id) {
                    CatalogRow(artist.name, null, artist.artworkUrl, R.drawable.ic_car_artist,
                        owned?.contains(artist.id) == true, stringResource(R.string.community_find_albums)) {
                        kind = DiscoveryKind.Albums
                        search(artist.name)
                    }
                }
            }
        }
    }
}

/** The catalogue names the size of a picture in its address. */
private val PICTURE_SIZE = Regex("/\\d{2,4}x\\d{2,4}-")

/** The record everyone is asking for, large, with its action on it. */
@Composable
private fun CatalogHero(album: FfiAudiofonyxCatalogAlbum, owned: Boolean, find: () -> Unit) {
    Surface(onClick = find, enabled = !owned, shape = TileShape, color = Ink) {
        Box(Modifier.fillMaxWidth().heightIn(max = 380.dp).aspectRatio(1f, matchHeightConstraintsFirst = false)) {
            CatalogCover(album.artworkUrl?.replace(PICTURE_SIZE, "/1000x1000-"), R.drawable.ic_library, Modifier.matchParentSize(), 1000)
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6040A10))))
                .padding(start = 16.dp, end = 16.dp, top = 90.dp, bottom = 16.dp)) {
                Text(album.title, color = Color.White, fontSize = 30.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(album.artist, Modifier.padding(top = 4.dp, bottom = 12.dp), color = Color(0xFFDBE6EA),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Surface(shape = ButtonShape, color = Mint, contentColor = Color(0xFF062C24)) {
                    Text(stringResource(if (owned) R.string.community_in_library else R.string.community_find_songs),
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun NativeMusicRequests(
    app: AudiofonyxApplication, account: SavedAudioAccount, initial: MusicRequestDraft?,
) {
    var draft by rememberSaveable(initial, stateSaver = MusicRequestDraftSaver) { mutableStateOf(initial) }
    var requests by remember { mutableStateOf<List<FfiAudiofonyxMusicRequest>?>(null) }
    var failure by remember { mutableStateOf<Exception?>(null) }
    var submitFailure by remember { mutableStateOf<Exception?>(null) }
    var sending by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, revision) {
        failure = null
        try {
            requests = app.nativeMusicRequests(account, 50u)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            failure = problem
        }
    }
    Text(stringResource(R.string.community_requests_explain), style = MaterialTheme.typography.bodyMedium)
    if (requests == null && failure == null) Notice(stringResource(R.string.browse_detail_loading), busy = true)
    failure?.let { CommunityFailure(it) { revision++ } }
    if (requests != null && failure == null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Button(onClick = {
            saved = false
            submitFailure = null
            draft = MusicRequestDraft()
        }) { Text(stringResource(R.string.community_new_request)) }
    }
    if (saved) Notice(stringResource(R.string.community_request_sent))
    val form = draft
    if (form != null && requests != null && failure == null) {
        AlertDialog(
            onDismissRequest = { if (!sending) draft = null },
            title = { Text(stringResource(R.string.community_new_request)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(form.title, { updated ->
                        draft = form.copy(title = updated.take(200), duration = if (updated == initial?.title) form.duration else 0uL)
                    }, enabled = !sending, singleLine = true, label = { Text(stringResource(R.string.community_song_title)) })
                    OutlinedTextField(form.artist, { draft = form.copy(artist = it.take(200), duration = 0uL) },
                        enabled = !sending, singleLine = true, label = { Text(stringResource(R.string.community_song_artist)) })
                    OutlinedTextField(form.album, { draft = form.copy(album = it.take(200), duration = 0uL) },
                        enabled = !sending, singleLine = true, label = { Text(stringResource(R.string.community_song_album)) })
                    submitFailure?.let { CommunityFailure(it, null) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (sending || form.title.isBlank()) return@TextButton
                    sending = true
                    submitFailure = null
                    scope.launch {
                        try {
                            val created = app.nativeCreateMusicRequest(account, form)
                            requests = (listOf(created) + requests.orEmpty()).distinctBy { it.id }
                            draft = null
                            saved = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (problem: Exception) {
                            submitFailure = problem
                        } finally {
                            sending = false
                        }
                    }
                }, enabled = !sending && form.title.isNotBlank()) {
                    Text(stringResource(if (sending) R.string.community_sending else R.string.community_send_request))
                }
            },
            dismissButton = { TextButton(onClick = { draft = null }, enabled = !sending) { Text(stringResource(R.string.community_cancel)) } },
        )
    }
    if (requests?.isEmpty() == true && failure == null) Notice(stringResource(R.string.community_requests_empty))
    if (!requests.isNullOrEmpty()) RowGroup { requests.orEmpty().forEach { item ->
        key(item.id) {
            CommunityCard(
                item.title.ifBlank { stringResource(R.string.community_request_fallback) },
                listOf(item.artist, item.album).filter(String::isNotBlank).joinToString(" · "),
            ) {
                Text(stringResource(when (item.status) {
                    "pending" -> R.string.community_request_pending
                    "approved" -> R.string.community_request_approved
                    "rejected" -> R.string.community_request_rejected
                    else -> R.string.community_request_unknown
                }), color = MaterialTheme.colorScheme.primary)
                CommunityDate(item.createdAt)
            }
        }
    } }
}

@Composable
private fun NativeNotifications(
    app: AudiofonyxApplication, account: SavedAudioAccount, openAlbum: (FfiMusicEntry) -> Unit,
) {
    var rows by remember { mutableStateOf(emptyList<FfiAudiofonyxNotification>()) }
    var unread by remember { mutableStateOf<UInt?>(null) }
    var cursor by remember { mutableStateOf<Long?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Exception?>(null) }
    var loading by remember { mutableStateOf(true) }
    var failedAction by remember { mutableStateOf<Exception?>(null) }
    var saving by remember { mutableStateOf<Long?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, revision) {
        loading = true
        failure = null
        try {
            val page = app.nativeNotifications(account, if (loaded) cursor else null, 25u)
            rows = (rows + page.notifications).distinctBy { it.id }
            cursor = page.nextCursor
            unread = page.unread
            loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: Exception) {
            failure = problem
        } finally {
            loading = false
        }
    }
    unread?.toInt()?.let { Text(pluralStringResource(R.plurals.community_unread, it, it)) }
    if (loading) Notice(stringResource(R.string.browse_detail_loading), busy = true)
    failure?.let { CommunityFailure(it) { revision++ } }
    failedAction?.let { CommunityFailure(it, null) }
    if (loaded && rows.isEmpty()) Notice(stringResource(R.string.community_notifications_empty))
    if (rows.isNotEmpty()) RowGroup { rows.forEach { item ->
        key(item.id) {
            CommunityCard(item.title, stringResource(when (item.kind) {
                "request_pending" -> R.string.community_request_pending
                "request_approved" -> R.string.community_request_approved
                "request_rejected" -> R.string.community_request_rejected
                "request_available" -> R.string.community_request_available
                "request_failed", "download_failed" -> R.string.community_notice_failed
                else -> R.string.community_notification
            })) {
                CommunityDate(item.createdAt)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!item.read) TextButton(enabled = saving == null, onClick = {
                        if (saving != null) return@TextButton
                        saving = item.id
                        failedAction = null
                        scope.launch {
                            try {
                                app.nativeReadNotification(account, item.id)
                                rows = rows.map { if (it.id == item.id) it.copy(read = true) else it }
                                unread = unread?.let { if (it > 0u) it - 1u else 0u }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (problem: Exception) {
                                failedAction = problem
                            } finally {
                                saving = null
                            }
                        }
                    }) { Text(stringResource(R.string.community_mark_read)) }
                    val albumId = item.albumId
                    if (albumId != null) TextButton(onClick = { openAlbum(FfiMusicEntry(albumId, "")) }) {
                        Text(stringResource(R.string.community_open_album))
                    }
                }
            }
        }
    } }
    if (cursor != null && !loading && failure == null) TextButton(onClick = { revision++ }) {
        Text(stringResource(R.string.community_more_notifications))
    }
}

@Composable
private fun CommunityDate(value: String) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val date = remember(value, locale) {
        runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.parse(value)) }.getOrNull()
    }
    if (!date.isNullOrBlank()) Text(date,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CommunityCard(title: String, subtitle: String?, content: @Composable () -> Unit) {
    Box(Modifier.groupedRow()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.Start) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            content()
        }
    }
}

@Composable
private fun CommunityFailure(problem: Exception, retry: (() -> Unit)?) {
    Notice(stringResource(when (problem) {
        is CoreException.PermissionDenied, is CoreException.InvalidCredentialInput -> R.string.community_permission
        is CoreException.ServerUnreachable -> R.string.community_connection_lost
        else -> R.string.community_unavailable
    }), error = true)
    if (retry != null) TextButton(onClick = retry) { Text(stringResource(R.string.browse_retry)) }
}
