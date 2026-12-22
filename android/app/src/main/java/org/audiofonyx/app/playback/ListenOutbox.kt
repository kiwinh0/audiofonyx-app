package org.audiofonyx.app.playback

import android.content.Context
import org.audiofonyx.app.SavedAudioAccount
import org.json.JSONArray
import org.json.JSONObject

internal data class PendingListen(
    val id: String,
    val trackId: String,
    val playedMs: Long,
    val occurredAt: Long,
    val instanceId: String? = null,
)

/** Only event facts are persisted here. The active catalog supplies credentials when available. */
internal class ListenOutbox(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.listen-outbox.v1", Context.MODE_PRIVATE)

    @Synchronized
    fun pending(account: SavedAudioAccount): List<PendingListen> {
        val rows = runCatching { JSONArray(preferences.getString(key(account), "[]")) }.getOrNull()
            ?: return emptyList()
        return (0 until rows.length()).mapNotNull { index -> runCatching {
            val row = rows.getJSONObject(index)
            PendingListen(row.getString("event"), row.getString("track"), row.getLong("played"), row.getLong("at"),
                row.optString("instance").takeIf { it.isNotBlank() })
        }.getOrNull() }
    }

    @Synchronized
    fun enqueue(account: SavedAudioAccount, event: PendingListen) {
        val existing = current(account)
        if (existing.none { it.id == event.id }) write(account, (existing + event).takeLast(2_000))
    }

    @Synchronized
    fun current(account: SavedAudioAccount): List<PendingListen> {
        val existing = pending(account)
        val cutoff = System.currentTimeMillis() - 90L * 24 * 60 * 60 * 1_000
        return existing.filter { it.occurredAt >= cutoff }.also {
            if (it.size != existing.size) write(account, it)
        }
    }

    @Synchronized
    fun acknowledge(account: SavedAudioAccount, id: String) {
        write(account, pending(account).filterNot { it.id == id })
    }

    @Synchronized
    fun clear(account: SavedAudioAccount) {
        check(preferences.edit().remove(key(account)).commit())
    }

    private fun write(account: SavedAudioAccount, events: List<PendingListen>) {
        val rows = JSONArray()
        events.forEach { event ->
            rows.put(JSONObject().put("event", event.id).put("track", event.trackId)
                .put("played", event.playedMs).put("at", event.occurredAt).put("instance", event.instanceId))
        }
        check(preferences.edit().putString(key(account), rows.toString()).commit())
    }

    private fun key(account: SavedAudioAccount) =
        "${account.provider}:${account.serverId}:${account.accountId}:${account.userId}"
}
