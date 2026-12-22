package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.audiofonyx.app.DownloadedLibrary
import org.audiofonyx.app.albumOrder
import org.audiofonyx.app.AudiofonyxApplication
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.app.cacheKey
import org.audiofonyx.core.FfiMusicEntry

internal enum class CarCategory(private val titleRes: Int) {
    Album(R.string.ui_album), LocalArtist(R.string.ui_downloaded_artist), LocalAlbum(R.string.ui_downloaded_album),
    Artists(R.string.ui_artists), Albums(R.string.ui_albums), Songs(R.string.ui_songs), Artist(R.string.ui_discography),
    ArtistSongs(R.string.ui_all_songs), ArtistAlbums(R.string.ui_all_albums),;

    val title: String get() = uiText(titleRes)
}

// The outer Media3 folder already carries the account. Escape each component
// separately because names and metadata keys can contain separators.
internal data class CarBranch(
    val category: CarCategory,
    val library: String? = null,
    val artist: String? = null,
    val first: Int = 0,
    val end: Int = Int.MAX_VALUE,
    val downloads: Boolean = false,
    val disc: UInt? = null,
) {
    val isAlbum get() = category == CarCategory.Album || category == CarCategory.LocalAlbum

    fun encode(): String = (if (downloads) "local:" else "") + listOf(category.name, library.orEmpty(), artist.orEmpty(), first.toString(), end.toString())
        .joinToString(":") { requireNotNull(Uri.encode(it)) } + (disc?.let { ":$it" } ?: "")

    companion object {
        fun decode(value: String): CarBranch {
            val local = value.startsWith("local:")
            val fields = value.removePrefix("local:").split(':', limit = 6).map { requireNotNull(Uri.decode(it)) }
            require(fields.size in 5..6)
            val branch = CarBranch(CarCategory.valueOf(fields[0]), fields[1].ifEmpty { null },
                fields[2].ifEmpty { null }, fields[3].toInt(), fields[4].toInt(), local, fields.getOrNull(5)?.toUInt())
            if (branch.disc != null) require(branch.isAlbum && branch.disc > 0u)
            if (local) require(branch.library == null && branch.category in setOf(
                CarCategory.Artists, CarCategory.Albums, CarCategory.Songs, CarCategory.LocalArtist, CarCategory.LocalAlbum,
                CarCategory.ArtistAlbums, CarCategory.ArtistSongs,
            ))
            require(branch.first >= 0 && branch.first < branch.end)
            require((branch.category in setOf(CarCategory.Album, CarCategory.Artist, CarCategory.ArtistAlbums, CarCategory.ArtistSongs, CarCategory.LocalArtist, CarCategory.LocalAlbum)) ==
                (branch.artist != null))
            return branch
        }
    }
}

internal const val CAR_FOLDER_SIZE = 36
internal const val CAR_ARTIST_FOLDER_SIZE = 20

internal fun rangeLabel(name: String): String =
    if (name.codePointCount(0, name.length) <= 12) name
    else name.substring(0, name.offsetByCodePoints(0, 11)).trimEnd() + "…"

// Some head units request a single unbounded page. Keep each folder small
// enough to browse without relying on a second onGetChildren request.
internal fun carRanges(first: Int, end: Int, capacity: Int = CAR_FOLDER_SIZE): List<IntRange> {
    require(capacity >= 2)
    val count = end.toLong() - first
    if (count <= capacity) return emptyList()
    val groups = minOf((count + capacity - 1) / capacity, capacity.toLong())
    val width = (count + groups - 1) / groups
    return (first.toLong() until end.toLong() step width).map {
        it.toInt() until minOf(it + width, end.toLong()).toInt()
    }
}

internal fun DownloadedLibrary.songs(branch: CarBranch): List<FfiTrack> = when (branch.category) {
    CarCategory.LocalAlbum -> albumSongs(requireNotNull(branch.artist))
    CarCategory.LocalArtist, CarCategory.ArtistSongs -> artistSongs(requireNotNull(branch.artist))
    CarCategory.Songs -> music
    else -> error("Expected a downloaded collection")
}

internal class CarCatalog(private val app: AudiofonyxApplication) {
    private data class Key(val account: String, val library: String?, val category: CarCategory, val revision: Int, val directory: Int)
    private data class Directory(val created: Long, val rows: List<FfiMusicEntry>)
    private val cache = LruCache<Key, Directory>(4)
    private val lock = Mutex()

    private data class AlbumKey(val owner: String, val id: String, val revision: Int, val directory: Int)
    private data class Album(val created: Long, val songs: List<FfiTrack>)
    private val albums = LruCache<AlbumKey, Album>(4)
    private val albumLock = Mutex()

    fun invalidate() {
        cache.evictAll()
        albums.evictAll()
    }

    suspend fun album(account: SavedAudioAccount, id: String): List<FfiTrack> = albumLock.withLock {
        val key = AlbumKey(account.cacheKey(), id, app.state().libraryRevision, app.directoryRevision.value)
        fun active(): Boolean {
            val state = app.state()
            return state.account == account && !state.offlineOnly && state.libraryRevision == key.revision &&
                app.directoryRevision.value == key.directory
        }
        check(active())
        albums.get(key)?.takeIf { SystemClock.elapsedRealtime() - it.created < 300_000L }
            ?.let { return@withLock it.songs }
        val songs = mutableListOf<FfiTrack>()
        var offset = 0u
        while (true) {
            val page = app.downloadCollectionPage(account, id, false, offset, 100u)
            check(active() && page.tracks.all(account::owns))
            songs.addAll(page.tracks)
            val next = page.next ?: break
            check(next > offset)
            offset = next
        }
        songs.sortWith(albumOrder)
        albums.put(key, Album(SystemClock.elapsedRealtime(), songs))
        songs
    }

    suspend fun entries(account: SavedAudioAccount, branch: CarBranch): List<FfiMusicEntry> {
        val key = Key(account.cacheKey(), branch.library, branch.category, app.state().libraryRevision,
            app.directoryRevision.value)
        return lock.withLock {
            cache.get(key)?.takeIf { SystemClock.elapsedRealtime() - it.created < 300_000L }
                ?.let { return@withLock it.rows }
            val entries = linkedMapOf<String, FfiMusicEntry>()
            var offset = 0u
            while (true) {
                val (page, next) = when (branch.category) {
                    CarCategory.Artists -> {
                        val artists = app.browseArtists(account, branch.library, offset, 200u)
                        artists to (offset + artists.size.toUInt()).takeIf { artists.size == 200 }
                    }
                    CarCategory.Albums -> app.browseAlbumPage(account, branch.library, offset, 200u)
                    else -> error("Category is not indexable")
                }
                check(app.state().account == account && app.state().libraryRevision == key.revision &&
                    app.directoryRevision.value == key.directory)
                val before = entries.size
                page.forEach { entries[it.id] = it }
                if (next == null) break
                check(next > offset && (page.isEmpty() || entries.size > before))
                offset = next
            }
            val rows = if (branch.category == CarCategory.Artists) entries.values.toList()
                else entries.values.map { voiceKey(it.name) to it }.sortedBy { it.first }.map { it.second }
            cache.put(key, Directory(SystemClock.elapsedRealtime(), rows))
            rows
        }
    }
}
