package org.audiofonyx.app.playback

import android.content.Context
import androidx.core.content.edit
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiTrack
import org.json.JSONArray

internal class FavoriteSnapshots(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.smart-favorites.v1", Context.MODE_PRIVATE)

    fun load(account: SavedAudioAccount): List<FfiTrack> {
        val raw = preferences.getString(key(account), null) ?: return emptyList()
        return runCatching {
            val tracks = JSONArray(raw)
            (0 until tracks.length()).mapNotNull { index ->
                runCatching { trackFromJson(account, tracks.getJSONObject(index)) }.getOrNull()
            }
        }.getOrDefault(emptyList())
    }

    fun save(account: SavedAudioAccount, tracks: List<FfiTrack>) {
        val rows = JSONArray()
        tracks.filter(account::owns).forEach { rows.put(trackJson(it)) }
        preferences.edit { putString(key(account), rows.toString()) }
    }

    // Keep IDs separately so the limit on smart-list metadata never hides a download.
    private fun idsKey(account: SavedAudioAccount) = "ids:${key(account)}"

    private fun ids(account: SavedAudioAccount): List<String> {
        val raw = preferences.getString(idsKey(account), null)
        if (raw != null) {
            try {
                val rows = JSONArray(raw)
                return List(rows.length()) { rows.getString(it) }
            } catch (_: org.json.JSONException) {
                // Older installations can still recover from the metadata snapshot.
            }
        }
        return load(account).map { it.id }
    }

    fun downloaded(account: SavedAudioAccount, music: List<FfiTrack>): List<FfiTrack> {
        val local = music.associateBy { it.id }
        return ids(account).mapNotNull(local::get)
    }

    private fun saveIds(account: SavedAudioAccount, ids: Collection<String>) {
        preferences.edit { putString(idsKey(account), JSONArray(ids).toString()) }
    }

    private data class Scan(val account: SavedAudioAccount, var next: UInt, val ids: LinkedHashSet<String>)
    private var scan: Scan? = null

    fun resetScan() { scan = null }

    // Calls are serialized with account changes and favorite edits by operationLock.
    fun recordPage(account: SavedAudioAccount, start: UInt, tracks: List<FfiTrack>, next: UInt?) {
        if (start == 0u) scan = Scan(account, 0u, linkedSetOf())
        val pending = scan?.takeIf { it.account == account && it.next == start } ?: return
        tracks.mapTo(pending.ids) { it.id }
        if (next != null) {
            pending.next = next
        } else {
            saveIds(account, pending.ids)
            scan = null
        }
    }

    fun change(account: SavedAudioAccount, track: FfiTrack, favorite: Boolean, limit: Int) {
        scan = null
        val remaining = ids(account).filterNot { it == track.id }
        saveIds(account, if (favorite) listOf(track.id) + remaining else remaining)
        val rows = load(account).filterNot { it.id == track.id }
        save(account, (if (favorite) listOf(track) + rows else rows).take(limit))
    }

    fun clear(account: SavedAudioAccount) {
        if (scan?.account == account) scan = null
        preferences.edit {
            remove(key(account))
            remove(idsKey(account))
        }
    }

    private fun key(account: SavedAudioAccount) = "${account.provider}:${account.serverId}:${account.accountId}"
}
