package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import android.content.Context
import androidx.core.content.edit
import androidx.media3.common.Player
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.app.playbackTime
import org.audiofonyx.core.FfiProvider
import org.audiofonyx.core.FfiTrack
import org.json.JSONArray
import org.json.JSONObject

// Only used in memory. An occurrence, not a track ID, identifies a place in a queue.
internal class OfflineOrigin(val tracks: List<FfiTrack>, val positions: List<Int>)
internal class OfflineSlot(val origin: OfflineOrigin, val index: Int)

internal data class SavedPlayback(
    val tracks: List<FfiTrack>,
    val index: Int,
    val positionMs: Long,
    val repeatMode: Int,
    val shuffle: Boolean,
    val origin: OfflineOrigin? = null,
) {
    val currentTrack: FfiTrack get() = tracks[index]

    fun detail(): String {
        val label = if (origin != null) uiText(R.string.ui_downloads) else uiText(R.string.ui_queue)
        return uiText(R.string.ui_resume_description, label, index + 1, tracks.size, playbackTime(positionMs))
    }

    fun downloadedOnly(available: (FfiTrack) -> Boolean): SavedPlayback? {
        val files = mutableMapOf<String, Boolean>()
        val playable = tracks.indices.filter { i -> files.getOrPut(tracks[i].id) { available(tracks[i]) } }
        if (playable.size == tracks.size) return this
        val selected = playable.indexOfFirst { it >= index }.takeIf { it >= 0 }
            ?: playable.lastIndex.takeIf { it >= 0 }
            ?: return null
        return copy(
            tracks = playable.map(tracks::get),
            origin = OfflineOrigin(origin?.tracks ?: tracks, origin?.let { source ->
                playable.map { source.positions[it] }
            } ?: playable),
            index = selected,
            positionMs = if (playable[selected] == index) positionMs else 0L,
        )
    }
}

internal fun SavedAudioAccount.owns(track: FfiTrack): Boolean =
    track.serverId == serverId && track.accountId == accountId && track.provider == FfiProvider.AUDIOFONYX

/** App-private metadata. Stream URLs, request headers and credentials stay outside this store. */
internal class PlaybackResumeStore(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.playback.v1", Context.MODE_PRIVATE)

    // Android rewrites an entire preferences file on edit. Keep the frequently
    // changing cursor outside the file containing the full playlist.
    private val cursors = context.getSharedPreferences("audiofonyx.playback.cursor.v1", Context.MODE_PRIVATE)
    private class Cached(val owner: String, val generation: String, val state: SavedPlayback)
    private var cached: Cached? = null

    @Synchronized
    fun load(account: SavedAudioAccount): SavedPlayback? {
        val owner = key(account)
        cached?.takeIf { it.owner == owner }?.let { return it.state }
        val raw = preferences.getString(owner, null) ?: return null
        return runCatching {
            val state = JSONObject(raw)
            val entries = state.getJSONArray("tracks")
            val tracks = List(entries.length()) { trackFromJson(account, entries.getJSONObject(it)) }
            require(tracks.isNotEmpty() && tracks.all { it.id.isNotBlank() })
            val generation = state.optString("generation")
            val cursor = cursors.getString(owner, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
                ?.takeIf { generation.isNotEmpty() && it.optString("generation") == generation &&
                    it.optInt("index", -1) in tracks.indices && it.optLong("positionMs", -1L) >= 0L }
                ?: state
            val index = cursor.getInt("index")
            require(index in tracks.indices)
            val repeat = when (cursor.optInt("repeatMode")) {
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
                else -> Player.REPEAT_MODE_OFF
            }
            val saved = SavedPlayback(tracks, index, cursor.getLong("positionMs").coerceAtLeast(0L),
                repeat, cursor.optBoolean("shuffle"))
            cached = Cached(owner, generation, saved)
            saved
        }.getOrNull()
    }

    @Synchronized
    fun save(account: SavedAudioAccount, state: SavedPlayback) {
        if (state.index !in state.tracks.indices) return
        val owner = key(account)
        val same = cached?.takeIf {
            it.owner == owner && it.generation.isNotEmpty() && it.state.tracks === state.tracks
        }
        if (same == null && state.tracks.any { !account.owns(it) }) return
        val generation = same?.generation ?: java.util.UUID.randomUUID().toString()
        val value = JSONObject()
            .put("generation", generation)
            .put("index", state.index)
            .put("positionMs", state.positionMs)
            .put("repeatMode", state.repeatMode)
            .put("shuffle", state.shuffle)
        if (same == null) {
            val entries = JSONArray()
            state.tracks.forEach { entries.put(trackJson(it)) }
            value.put("tracks", entries)
            preferences.edit { putString(owner, value.toString()) }
        } else {
            cursors.edit { putString(owner, value.toString()) }
        }
        cached = Cached(owner, generation, state)
    }

    @Synchronized
    fun clear(account: SavedAudioAccount) {
        val owner = key(account)
        if (cached?.owner == owner) cached = null
        preferences.edit { remove(owner) }
        cursors.edit { remove(owner) }
    }

    private fun key(account: SavedAudioAccount) = "${account.provider}:${account.serverId}:${account.accountId}"
}

internal const val RESUME_MEDIA_ID = "audiofonyx:resume"


internal fun trackJson(track: FfiTrack): JSONObject = JSONObject()
    .put("id", track.id)
    .put("title", track.title)
    .put("artist", track.artist)
    .put("album", track.album)
    .put("albumId", track.albumId)
    .put("podcastId", track.podcastId)
    .put("episodeId", track.episodeId)
    .put("podcastTitle", track.podcastTitle)
    .put("trackNumber", track.trackNumber?.toLong())
    .put("discNumber", track.discNumber?.toLong())
    .put("year", track.year)
    .put("releaseKind", track.releaseKind)
    .put("hasCover", track.hasCover)
    .put("durationSeconds", track.durationSeconds?.takeIf(Double::isFinite))

internal fun trackFromJson(account: SavedAudioAccount, row: JSONObject): FfiTrack = FfiTrack(
    serverId = account.serverId,
    accountId = account.accountId,
    provider = FfiProvider.AUDIOFONYX,
    id = row.getString("id"),
    title = row.getString("title"),
    artist = row.optString("artist").takeIf(String::isNotBlank),
    album = row.optString("album").takeIf(String::isNotBlank),
    trackNumber = row.optLong("trackNumber").takeIf { it in 1L..UInt.MAX_VALUE.toLong() }?.toUInt(),
    discNumber = row.optLong("discNumber").takeIf { it in 1L..UInt.MAX_VALUE.toLong() }?.toUInt(),
    year = row.optInt("year").takeIf { it > 0 },
    releaseKind = row.optString("releaseKind", "album"),
    albumId = row.optString("albumId").takeIf(String::isNotBlank),
    podcastId = row.optString("podcastId").takeIf(String::isNotBlank),
    episodeId = row.optString("episodeId").takeIf(String::isNotBlank),
    podcastTitle = row.optString("podcastTitle").takeIf(String::isNotBlank),
    hasCover = row.optBoolean("hasCover"),
    durationSeconds = row.optDouble("durationSeconds").takeIf { it.isFinite() && it >= 0.0 },
)
