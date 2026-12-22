package org.audiofonyx.app.playback

import android.os.Bundle
import android.provider.MediaStore
import java.text.Normalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.audiofonyx.app.AudiofonyxApplication
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiTrack
import kotlin.random.Random

internal enum class VoiceKind(val collection: FfiMusicCollection? = null) {
    Song, Artist(FfiMusicCollection.ARTIST), Album(FfiMusicCollection.ALBUM), Playlist(FfiMusicCollection.PLAYLIST),
}

internal data class VoiceQuery(
    val term: String,
    val kind: VoiceKind?,
    val artist: String? = null,
    val album: String? = null,
) {
    companion object {
        // Android Auto uses this extras key for voice requests by playlist name.
        @Suppress("DEPRECATION")
        fun parse(query: String, extras: Bundle?): VoiceQuery {
            fun value(key: String) = extras?.getString(key)?.trim()?.takeIf(String::isNotEmpty)
            val title = value(MediaStore.EXTRA_MEDIA_TITLE)
            val artist = value(MediaStore.EXTRA_MEDIA_ARTIST)
            val album = value(MediaStore.EXTRA_MEDIA_ALBUM)
            val playlist = value(MediaStore.EXTRA_MEDIA_PLAYLIST)
            val kind = when (value(MediaStore.EXTRA_MEDIA_FOCUS)) {
                MediaStore.Audio.Media.ENTRY_CONTENT_TYPE -> VoiceKind.Song
                MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE -> VoiceKind.Artist
                MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE -> VoiceKind.Album
                "vnd.android.cursor.item/playlist" -> VoiceKind.Playlist
                else -> when {
                    playlist != null -> VoiceKind.Playlist
                    title != null -> VoiceKind.Song
                    album != null -> VoiceKind.Album
                    artist != null -> VoiceKind.Artist
                    else -> null
                }
            }
            val name = when (kind) {
                VoiceKind.Song -> title
                VoiceKind.Artist -> artist
                VoiceKind.Album -> album
                VoiceKind.Playlist -> playlist
                null -> null
            }
            if (kind != null) return VoiceQuery((name ?: query).trim(), kind, artist, album)
            val trimmed = query.trim()
            val first = trimmed.substringBefore(' ')
            val inferred = when (voiceKey(first)) {
                "cancion", "song" -> VoiceKind.Song
                "artista", "artist" -> VoiceKind.Artist
                "album" -> VoiceKind.Album
                "lista", "playlist" -> VoiceKind.Playlist
                else -> null
            }
            val rest = trimmed.substringAfter(' ', "").trim()
            return if (inferred != null && rest.isNotEmpty()) VoiceQuery(rest, inferred) else VoiceQuery(trimmed, null)
        }
    }
}

internal data class MusicMatch(
    val kind: VoiceKind,
    val id: String,
    val title: String,
    val track: FfiTrack? = null,
    val smartList: SmartList? = null,
)

private val marks = Regex("\\p{M}+")
private val separators = Regex("[^\\p{L}\\p{N}]+")

internal fun voiceKey(text: String): String =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
        .replace(marks, "").replace(separators, " ").trim()

internal fun voiceMatch(name: String?, term: String) = voiceScore(voiceKey(name.orEmpty()), voiceKey(term))

private fun voiceScore(text: String, query: String): Int {
    if (query.isEmpty()) return 0
    return when {
        text == query -> 3
        text.startsWith("$query ") -> 2
        " $query " in " $text " -> 1
        else -> 0
    }
}

// Rank once per row, retaining at most one page per score even for large offline libraries.
internal fun <T> Sequence<T>.voiceResults(term: String, limit: Int, title: (T) -> String): List<T> {
    val query = voiceKey(term)
    if (query.isEmpty() || limit <= 0) return emptyList()
    val buckets = List(3) { mutableListOf<T>() }
    for (row in this) {
        val score = voiceScore(voiceKey(title(row)), query)
        if (score == 0) continue
        val group = buckets[3 - score]
        if (group.size < limit) group.add(row)
        if (buckets.first().size == limit) break
    }
    return buckets.asSequence().flatten().take(limit).toList()
}

internal class VoiceSearch(private val app: AudiofonyxApplication) {
    suspend fun find(account: SavedAudioAccount, query: VoiceQuery): List<MusicMatch> = coroutineScope {
        val term = query.term
        if (term.length > 512 || voiceKey(term).isEmpty()) return@coroutineScope emptyList()
        val connection = app.state()
        check(connection.account == account)
        val kinds = query.kind?.let(::listOf) ?: VoiceKind.entries
        val results = kinds.map { kind ->
            async {
                try {
                    Result.success(findKind(account, query, kind))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
        }.awaitAll()
        val latest = app.state()
        check(latest.account == account && latest.offlineOnly == connection.offlineOnly &&
            latest.selectedLibraryId == connection.selectedLibraryId && latest.libraryRevision == connection.libraryRevision)
        val matches = results.flatMap { it.getOrNull().orEmpty() }
        if (matches.isEmpty()) results.firstOrNull { it.isFailure }?.getOrThrow()
        matches.asSequence().voiceResults(term, matches.size) { it.title }
    }

    private suspend fun findKind(account: SavedAudioAccount, query: VoiceQuery, kind: VoiceKind): List<MusicMatch> {
        val term = query.term
        if (kind == VoiceKind.Song) {
            return app.voiceTracks(account, term, SEARCH_LIMIT).filter { track ->
                (query.artist == null || voiceMatch(track.artist, query.artist) > 0) &&
                    (query.album == null || voiceMatch(track.album, query.album) > 0)
            }.map { MusicMatch(VoiceKind.Song, it.id, it.title, track = it) }
        }
        val entries = app.voiceCollections(account, checkNotNull(kind.collection), term, SEARCH_LIMIT)
            .map { MusicMatch(kind, it.id, it.name) }
        return if (kind == VoiceKind.Playlist) entries + SmartList.entries
            .filter { voiceMatch(it.title, term) > 0 }
            .map { MusicMatch(kind, it.id, it.title, smartList = it) }
        else entries
    }

    suspend fun tracks(account: SavedAudioAccount, match: MusicMatch): List<FfiTrack> {
        match.track?.let { return listOf(it) }
        match.smartList?.let { list ->
            return app.smartLists(account, Random.nextInt(), refreshFavorites = true).entries[list].orEmpty()
        }
        return app.voiceCollectionTracks(account, checkNotNull(match.kind.collection), match.id, QUEUE_LIMIT)
    }

    suspend fun resolve(account: SavedAudioAccount, query: VoiceQuery): List<FfiTrack> {
        for (match in find(account, query).take(MAX_CANDIDATES)) {
            val tracks = tracks(account, match)
            if (tracks.isEmpty()) continue
            if (match.kind != VoiceKind.Album || query.artist == null ||
                tracks.any { voiceMatch(it.artist, query.artist) > 0 }) return tracks
        }
        return emptyList()
    }

    private companion object {
        const val SEARCH_LIMIT = 40
        const val MAX_CANDIDATES = 8
        const val QUEUE_LIMIT = 100u
    }
}
