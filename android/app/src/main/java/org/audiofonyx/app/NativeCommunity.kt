package org.audiofonyx.app

import androidx.compose.ui.graphics.Color
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

private enum class DiscoveryKind(@StringRes val title: Int) {
    Songs(R.string.browse_songs), Albums(R.string.browse_albums), Artists(R.string.community_artists),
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
internal fun CommunityNavigation(selected: CommunityPage, open: (CommunityPage) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = MaterialTheme.shapes.extraLarge,
        color = colors.surfaceContainerHigh) {
        Row(Modifier.padding(4.dp)) {
            listOf(CommunityPage.Discover, CommunityPage.Requests).forEach { page ->
                Surface(selected = page == selected, onClick = { open(page) }, modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.large, color = if (page == selected) colors.primary else Color.Transparent,
                    contentColor = if (page == selected) colors.onPrimary else colors.onSurfaceVariant) {
                    Text(stringResource(if (page == CommunityPage.Discover) R.string.nav_catalog else page.title),
                        Modifier.padding(vertical = 12.dp), maxLines = 1,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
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
    Text(stringResource(R.string.community_catalog_explain), style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        value = query, onValueChange = { query = it.take(200) },
        label = { Text(stringResource(R.string.community_catalog_search)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = {
            if (query.isNotBlank()) search(query)
        }),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { search(query) }, enabled = query.isNotBlank()) {
            Text(stringResource(R.string.community_search_action))
        }
        if (submitted.isNotBlank()) TextButton(onClick = { search("") }) { Text(stringResource(R.string.community_back_trending)) }
    }
    if (loading) Notice(stringResource(R.string.browse_detail_loading), busy = true)
    failure?.let { CommunityFailure(it) { revision++ } }
    val data = rows ?: return
    SectionHeading(if (submitted.isEmpty()) stringResource(R.string.community_trending)
        else stringResource(R.string.community_results, submitted))
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(DiscoveryKind.entries, key = { it.name }) { category ->
            FilterChip(selected = category == kind, onClick = { kind = category },
                label = { Text(stringResource(category.title)) })
        }
    }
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
                    val inLibrary = owned?.contains(track.id) == true
                    CommunityCard(track.title, listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · ")) {
                        if (inLibrary) Text(stringResource(R.string.community_in_library), color = MaterialTheme.colorScheme.primary)
                        else TextButton(onClick = {
                            requestTrack(MusicRequestDraft(track.title, track.artist, track.album, track.durationMs))
                        }) { Text(stringResource(R.string.community_request_track)) }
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
                    CommunityCard(album.title, info.joinToString(" · ")) {
                        if (owned?.contains(album.id) == true) {
                            Text(stringResource(R.string.community_in_library), color = MaterialTheme.colorScheme.primary)
                        } else TextButton(onClick = {
                            kind = DiscoveryKind.Songs
                            search(listOf(album.artist, album.title).filter(String::isNotBlank).joinToString(" "))
                        }) { Text(stringResource(R.string.community_find_songs)) }
                    }
                }
            }
        }
        DiscoveryKind.Artists -> {
            val owned = remember(data.membership) { data.membership?.artists?.toHashSet() }
            data.artists.distinctBy { it.id }.forEach { artist ->
                key(artist.id) {
                    CommunityCard(artist.name, null) {
                        if (owned?.contains(artist.id) == true) {
                            Text(stringResource(R.string.community_in_library), color = MaterialTheme.colorScheme.primary)
                        } else TextButton(onClick = {
                            kind = DiscoveryKind.Albums
                            search(artist.name)
                        }) { Text(stringResource(R.string.community_find_albums)) }
                    }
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
    if (requests != null && failure == null) Button(onClick = {
        saved = false
        submitFailure = null
        draft = MusicRequestDraft()
    }) { Text(stringResource(R.string.community_new_request)) }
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
    requests.orEmpty().forEach { item ->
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
    }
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
    rows.forEach { item ->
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
    }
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
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow) {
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
