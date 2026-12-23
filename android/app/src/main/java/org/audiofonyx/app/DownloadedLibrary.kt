package org.audiofonyx.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.owns
import org.audiofonyx.app.playback.voiceKey
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiTrack

internal val FfiTrack.albumDisc: UInt get() = discNumber?.coerceAtLeast(1u) ?: 1u

internal data class AlbumDisc(val number: UInt, val first: Int, val end: Int, val durationMs: Long?) {
    val size get() = end - first
    fun detail(): String = listOfNotNull(songCount(size), durationMs?.let(::playbackTime)).joinToString(" · ")
}

// Input already follows albumOrder. Positions always refer to the full album.
internal fun albumDiscs(songs: List<FfiTrack>): List<AlbumDisc> = buildList {
    var first = 0
    while (first < songs.size) {
        val number = songs[first].albumDisc
        var end = first
        var duration = 0.0
        while (end < songs.size && songs[end].albumDisc == number) {
            duration += songs[end].durationSeconds?.takeIf { it > 0.0 } ?: Double.NaN
            end++
        }
        val milliseconds = (duration * 1000).takeIf { it.isFinite() && it >= 1.0 }?.toLong()
        add(AlbumDisc(number, first, end, milliseconds))
        first = end
    }
}

// A stable sort preserves the source order for tied or missing numbers.
internal val albumOrder = compareBy<FfiTrack> { it.albumDisc }
    .thenBy { it.trackNumber?.takeIf { number -> number > 0u } ?: UInt.MAX_VALUE }

/** Only complete audio files in the active account belong to this index. */
internal class DownloadedLibrary(app: AudiofonyxApplication, val tracks: List<FfiTrack>) {
    val trackIds = tracks.mapTo(hashSetOf()) { it.id }
    val podcasts = tracks.filter { it.releaseKind == "podcast" }.groupBy {
        it.podcastId?.takeIf(String::isNotBlank) ?: it.albumId?.takeIf(String::isNotBlank)
            ?: it.podcastTitle ?: it.artist.orEmpty().ifBlank { uiText(R.string.ui_podcasts) }
    }.mapValues { (_, rows) -> rows.sortedBy { it.title.lowercase() } }
    val music = tracks.filterNot { it.releaseKind == "podcast" }
    private val credits = ArtistCredits(music.asSequence().mapNotNull { it.artist })
    private val byArtist = buildMap<String, MutableList<FfiTrack>> {
        for (track in music) {
            for (name in credits.namesFor(track.artist.orEmpty())) {
                getOrPut(name.lowercase()) { mutableListOf() }.add(track)
            }
        }
    }
    private val byAlbum = music.filterNot { it.album.isNullOrBlank() }.groupBy { track ->
        app.artworkAlbumId(track)?.takeIf(String::isNotBlank)
            ?: "local:${track.album.orEmpty().trim().lowercase()}\u0000${track.artist.orEmpty().trim().lowercase()}"
    }.mapValues { (_, songs) ->
        songs.sortedWith(albumOrder)
    }
    val artists = credits.names.map { FfiMusicEntry(it, it) }
    val albums = byAlbum.map { (id, rows) -> FfiMusicEntry(id, rows.first().album.orEmpty()) }
        .sortedBy { it.name.lowercase() }
    // Reuse album keys (including local fallbacks) so a guest credit opens the entire downloaded release.
    private val albumsByArtist = buildMap<String, MutableList<FfiMusicEntry>> {
        for (album in albums) {
            val names = byAlbum.getValue(album.id).asSequence()
                .flatMap { credits.namesFor(it.artist.orEmpty()).asSequence() }
                .map { it.lowercase() }.distinct()
            for (name in names) getOrPut(name) { mutableListOf() }.add(album)
        }
    }
    private val artistKeys = artists.map { voiceKey(it.name) }
    private val albumCredits = byAlbum.mapValues { (_, songs) ->
        songs.mapNotNull { it.artist?.trim()?.takeIf(String::isNotBlank) }.distinctBy { it.lowercase() }
    }
    private val albumKeys = albums.map { album ->
        voiceKey(album.name + " " + albumCredits.getValue(album.id).joinToString(" "))
    }
    private val songKeys = music.map { voiceKey("${it.title} ${it.artist.orEmpty()} ${it.album.orEmpty()}") }

    fun artistAlbums(id: String): List<FfiMusicEntry> = albumsByArtist[id.lowercase()].orEmpty()
    fun artistSongs(id: String): List<FfiTrack> = byArtist[id.lowercase()].orEmpty()
    fun albumSongs(id: String): List<FfiTrack> = byAlbum[id].orEmpty()

    fun groupDetail(artist: Boolean, id: String): String {
        if (artist) {
            val count = artistAlbums(id).size
            val songs = songCount(artistSongs(id).size)
            return if (count == 0) songs else "$songs · ${albumCount(count)}"
        }
        val songs = albumSongs(id)
        val credits = albumCredits[id].orEmpty()
        val artistLabel = if (credits.size > 1) uiText(R.string.ui_various_artists) else credits.firstOrNull()
        return listOfNotNull(artistLabel, songs.firstNotNullOfOrNull { it.year }?.toString(), songCount(songs.size)).joinToString(" · ")
    }

    fun matchingSongs(term: String): List<FfiTrack> {
        if (term.isBlank()) return music
        val words = voiceKey(term).takeIf(String::isNotEmpty)?.split(' ') ?: return emptyList()
        return music.filterIndexed { index, _ -> words.all { it in songKeys[index] } }
    }

    fun matchingGroups(artist: Boolean, term: String): List<FfiMusicEntry> {
        val entries = if (artist) artists else albums
        if (term.isBlank()) return entries
        val words = voiceKey(term).takeIf(String::isNotEmpty)?.split(' ') ?: return emptyList()
        val keys = if (artist) artistKeys else albumKeys
        return entries.filterIndexed { index, _ -> words.all { it in keys[index] } }
    }
}

internal class DownloadedIndex(private val app: AudiofonyxApplication) {
    private val lock = Mutex()
    private data class Snapshot(val owner: String, val revision: Int, val library: DownloadedLibrary)
    @Volatile private var cached: Snapshot? = null

    fun clear() { cached = null }

    suspend fun load(account: SavedAudioAccount): DownloadedLibrary = withContext(Dispatchers.IO) {
        lock.withLock {
            fun active() = app.state().account == account
            check(active())
            val owner = account.cacheKey()
            val revision = app.downloads.storageRevision.value
            cached?.takeIf { it.owner == owner && it.revision == revision }?.let { return@withLock it.library }
            val library = DownloadedLibrary(app, app.downloadFiles.tracks(account).filter(account::owns))
            check(active() && revision == app.downloads.storageRevision.value)
            cached = Snapshot(owner, revision, library)
            library
        }
    }
}
