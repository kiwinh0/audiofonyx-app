package org.audiofonyx.app

import android.util.LruCache
import androidx.compose.foundation.background
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.SmartList
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.app.playback.SmartLists
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack
import kotlin.random.Random

@Composable
internal fun ListeningHome(
    app: AudiofonyxApplication,
    account: SavedAudioAccount,
    connection: AudioConnectionState,
    canPlay: Boolean,
    play: (List<FfiTrack>, Int) -> Unit,
    open: (LibrarySection) -> Unit,
    openMix: (SmartList) -> Unit,
    openAlbum: (FfiMusicEntry) -> Unit,
) {
    var layout by remember(account) { mutableStateOf(app.homeLayout(account)) }
    HomeHeader(account, layout) {
        layout = it
        app.saveHomeLayout(account, it)
    }
    val offline = connection.offlineOnly
    val covers = remember(account) { LruCache<String, ImageBitmap>(20) }
    val history by app.localListening.version.collectAsState()
    val favorites by app.favoriteRevision.collectAsState()
    val storage by app.downloads.storageRevision.collectAsState()
    val seed = remember(account) { Random.nextInt() }
    var lists by remember(account, offline) { mutableStateOf<SmartLists?>(null) }
    var localError by remember(account, offline) { mutableStateOf(false) }
    val needsActivity = layout.any { it != HomeBlock.Albums && it != HomeBlock.Links }
    LaunchedEffect(account, offline, history, favorites, storage, needsActivity) {
        if (!needsActivity) {
            lists = null
            localError = false
            return@LaunchedEffect
        }
        try {
            lists = app.smartLists(account, seed, refreshFavorites = false)
            localError = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            localError = true
        }
    }

    val episodes = lists?.recentEpisodes.orEmpty()
    val mix = lists?.entries?.get(SmartList.Mix).orEmpty()
    val shelves = remember {
        mapOf(
            HomeBlock.Recent to SmartList.Recent,
            HomeBlock.MostPlayed to SmartList.MostPlayed,
            HomeBlock.Rediscover to SmartList.Rediscover,
        )
    }
    if (localError) Notice(uiText(R.string.ui_browse_account_activity_error), error = true)
    val library = connection.selectedLibraryId
    var albums by remember(account, library, offline, connection.libraryRevision) { mutableStateOf<List<FfiMusicEntry>?>(null) }
    var failed by remember(account, library, offline, connection.libraryRevision) { mutableStateOf(false) }
    val needsAlbums = HomeBlock.Albums in layout || HomeBlock.Feature in layout && mix.isEmpty() && (lists != null || localError)
    LaunchedEffect(account, library, offline, connection.libraryRevision, needsAlbums) {
        if (offline || !needsAlbums || albums != null) return@LaunchedEffect
        try {
            albums = app.browseAlbumPage(account, library, 0u, 10u).first
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    val feature = albums?.firstOrNull()
    val mixArt = mix.mapNotNull(app::artworkAlbumId).distinct().take(2)
    val visible = layout.filter {
        when (it) {
            HomeBlock.Feature -> mix.isNotEmpty() || feature != null
            HomeBlock.Recent, HomeBlock.MostPlayed, HomeBlock.Rediscover ->
                (it == HomeBlock.Recent && episodes.isNotEmpty()) ||
                    !lists?.entries?.get(shelves.getValue(it)).isNullOrEmpty()
            HomeBlock.Albums -> !offline
            HomeBlock.Links -> true
        }
    }
    if (visible.isEmpty()) {
        if (needsActivity && lists == null && !localError) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (offline) LibraryRow(R.drawable.ic_car_download, uiText(R.string.ui_browse_view_downloads)) { open(LibrarySection.Downloads) }
        else if (needsAlbums && albums == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        else LibraryRow(R.drawable.ic_library, uiText(R.string.ui_browse_explore_library)) { open(LibrarySection.Songs) }
    }
    visible.forEach { block ->
        key(block) {
            when (block) {
                HomeBlock.Feature -> {
                    HomeFeature(app, account, covers, mix, mixArt, feature, canPlay, connection.busy, play, openAlbum)
                }
                HomeBlock.Links -> {
                    val shortcuts = buildList {
                        if (!offline) addAll(listOf(LibrarySection.Artists, LibrarySection.Favorites))
                        add(LibrarySection.Downloads)
                        if (!offline) add(LibrarySection.Podcasts)
                        add(if (offline) LibrarySection.History else LibrarySection.Playlists)
                        add(LibrarySection.Mixes)
                    }
                    LazyRow(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(shortcuts) { section ->
                            FilledTonalButton(onClick = { open(section) }, enabled = !connection.busy,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                                Icon(painterResource(section.icon), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(section.label)
                            }
                        }
                    }
                }
                HomeBlock.Recent, HomeBlock.MostPlayed, HomeBlock.Rediscover -> {
                    val recent = lists?.entries?.get(shelves.getValue(block)).orEmpty().take(10)
                    if (block == HomeBlock.Recent && episodes.isNotEmpty()) {
                        ShelfHeading(uiText(R.string.ui_browse_recent_podcasts)) { open(LibrarySection.Podcasts) }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(episodes, key = { it.id }) { track ->
                                RecentEpisode(app, account, covers, track, canPlay) { play(listOf(track), 0) }
                            }
                        }
                    }
                    if (recent.isNotEmpty()) {
                        ShelfHeading(block.label) {
                            if (block == HomeBlock.Recent) open(LibrarySection.History) else openMix(shelves.getValue(block))
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(recent, key = { it.id }) { track ->
                                ShelfItem(app, account, covers, app.artworkAlbumId(track),
                                    track.title, track.artist, canPlay) { play(listOf(track), 0) }
                            }
                        }
                    }
                }
                HomeBlock.Albums -> {
                    ShelfHeading(uiText(R.string.ui_browse_explore_albums)) { open(LibrarySection.Albums) }
                    when {
                        failed -> Notice(uiText(R.string.ui_browse_home_artwork_error), error = true)
                        albums == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        albums.isNullOrEmpty() -> LibraryRow(R.drawable.ic_library, uiText(R.string.ui_browse_explore_library)) { open(LibrarySection.Songs) }
                        else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(if (HomeBlock.Feature in layout && mix.isEmpty() && albums.orEmpty().size > 1) albums.orEmpty().drop(1) else albums.orEmpty()) { album ->
                                ShelfItem(app, account, covers, album.id, album.name, null, !connection.busy) { openAlbum(album) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfHeading(title: String, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        TextButton(onClick = open) { Text(uiText(R.string.ui_browse_see_all)) }
    }
}

@Composable
private fun RecentEpisode(
    app: AudiofonyxApplication, account: SavedAudioAccount, cache: LruCache<String, ImageBitmap>,
    track: FfiTrack, enabled: Boolean, click: () -> Unit,
) {
    val checkpoint by produceState(0L, account, track.id) {
        value = withContext(Dispatchers.IO) {
            val current = app.savedPlayback(account)?.takeIf { it.currentTrack.id == track.id }?.positionMs ?: 0L
            LocalEpisodeProgress(app).checkpoint(account, track.id, current)
        }
    }
    val duration = track.durationSeconds?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() }
    val detail = when {
        checkpoint < 0 -> uiText(R.string.ui_played)
        checkpoint > 0 -> episodeProgressLabel(checkpoint, duration)
        else -> track.artist
    }
    ShelfItem(app, account, cache, track.id, track.title, detail, enabled, CarArtKind.Track,
        progress = duration?.takeIf { it > 0 && checkpoint > 0 }?.let { (checkpoint.toFloat() / it).coerceIn(0f, 1f) },
        click = click)
}

@Composable
private fun ShelfItem(
    app: AudiofonyxApplication, account: SavedAudioAccount, cache: LruCache<String, ImageBitmap>,
    albumId: String?, title: String, artist: String?, enabled: Boolean,
    kind: CarArtKind = CarArtKind.Album, progress: Float? = null, click: () -> Unit,
) {
    Surface(onClick = click, enabled = enabled, modifier = Modifier.width(136.dp), shape = MaterialTheme.shapes.medium) {
        Column {
            Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)) {
                AlbumCover(app, account, albumId, cache, Modifier.fillMaxWidth(), kind)
                if (progress != null) LinearProgressIndicator(progress = { progress }, color = Mint,
                    trackColor = Ink.copy(alpha = .7f), modifier = Modifier.fillMaxWidth().height(4.dp).align(Alignment.BottomCenter))
            }
            Text(title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
                maxLines = if (artist == null) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (!artist.isNullOrBlank()) Text(artist, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}


@Composable
private fun HomeFeature(
    app: AudiofonyxApplication, account: SavedAudioAccount, covers: LruCache<String, ImageBitmap>,
    mix: List<FfiTrack>, mixArt: List<String>, feature: FfiMusicEntry?, canPlay: Boolean, busy: Boolean,
    play: (List<FfiTrack>, Int) -> Unit, openAlbum: (FfiMusicEntry) -> Unit,
) {
    val personal = mix.isNotEmpty()
    Surface(onClick = { if (personal) play(mix, 0) else feature?.let(openAlbum) },
        enabled = if (personal) canPlay else !busy, shape = MaterialTheme.shapes.extraLarge,
        contentColor = Color.White) {
        val art = if (personal) mixArt else listOfNotNull(feature?.id)
        val background = rememberArtwork(app, account, art.firstOrNull(), covers)
        BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xFF173342))) {
            val compact = maxWidth < 320.dp
            Crossfade(background, Modifier.matchParentSize(), animationSpec = motion(300), label = uiText(R.string.ui_browse_cover_background)) { image ->
                if (image != null) Image(image, null, Modifier.fillMaxSize().blur(24.dp), contentScale = ContentScale.Crop)
            }
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                listOf(Color(0xFA101B32), Color(0xD1153441), Color(0x8221605D)))))
            Row(Modifier.fillMaxWidth()
                .padding(20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(if (personal) uiText(R.string.ui_browse_for_you) else uiText(R.string.ui_browse_your_library), letterSpacing = 1.5.sp,
                        style = MaterialTheme.typography.labelSmall, color = Mint)
                    Text(if (personal) uiText(R.string.ui_browse_your_mix) else feature?.name.orEmpty(),
                        style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Surface(shape = CircleShape, color = Mint, contentColor = Color(0xFF10243B)) {
                        Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(if (personal) R.drawable.ic_play else R.drawable.ic_library), null, Modifier.size(18.dp))
                            Text(if (personal) uiText(R.string.ui_listen) else uiText(R.string.ui_browse_view_album), Modifier.padding(start = 4.dp),
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                if (!compact) Box(Modifier.size(106.dp), contentAlignment = Alignment.Center) {
                    if (art.isEmpty()) MixCover(SmartList.Mix)
                    art.asReversed().forEachIndexed { index, id ->
                        AlbumCover(app, account, id, covers, Modifier.size(92.dp)
                            .rotate(if (index == 0) 10f else -8f).shadow(10.dp, MaterialTheme.shapes.medium)
                            .clip(MaterialTheme.shapes.medium))
                    }
                }
            }
        }
    }
}
