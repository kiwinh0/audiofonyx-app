package org.audiofonyx.app

internal val podcastSpeeds = listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
internal fun Float.speedLabel() = toString().removeSuffix(".0").replace('.', ',') + "×"

internal fun episodeProgressLabel(position: Long, duration: Long?): String =
    if (duration != null && duration > position) uiText(R.string.ui_episode_remaining, playbackTime(duration - position + 999))
    else uiText(R.string.ui_episode_continue, playbackTime(position))

/** A position waiting to reach the server, or the one just read from it. */
internal data class EpisodeCheckpoint(
    val trackId: String,
    val episodeId: String,
    val position: Long,
    val changedAt: Long,
)

/**
 * Episode checkpoints, kept on the phone so they work offline and reconciled with
 * the server, where the newest change wins. Keys are scoped to this server account.
 */
internal class LocalEpisodeProgress(private val app: AudiofonyxApplication) {
    private fun store(account: SavedAudioAccount) =
        app.getSharedPreferences("audiofonyx.episodes.v2-" + account.cacheKey(), 0)

    fun speed(account: SavedAudioAccount, id: String): Float =
        store(account).getFloat("speed:$id", 1f).takeIf { it in podcastSpeeds } ?: 1f

    fun saveSpeed(account: SavedAudioAccount, id: String, speed: Float) {
        if (speed in podcastSpeeds) store(account).edit().putFloat("speed:$id", speed).apply()
    }

    fun checkpoint(account: SavedAudioAccount, id: String, fallback: Long = 0): Long =
        store(account).getLong("position:$id", fallback)

    fun resume(account: SavedAudioAccount, id: String, fallback: Long = 0): Long =
        checkpoint(account, id, fallback).coerceAtLeast(0)

    fun record(account: SavedAudioAccount, id: String, episodeId: String?, position: Long, completed: Boolean) {
        val edit = store(account).edit().putLong("position:$id", if (completed) -1 else position.coerceAtLeast(0))
            .putLong("changed:$id", System.currentTimeMillis())
        if (episodeId != null) edit.putString("episode:$id", episodeId)
        edit.apply()
    }

    fun link(account: SavedAudioAccount, id: String, episodeId: String) {
        store(account).edit().putString("episode:$id", episodeId).apply()
    }

    /** Track identifiers by the server's episode identifier. */
    fun linked(account: SavedAudioAccount): Map<String, String> =
        store(account).all.entries.mapNotNull { (key, value) ->
            if (key.startsWith("episode:") && value is String) value to key.removePrefix("episode:") else null
        }.toMap()

    /** Takes the server's position unless this phone changed it afterwards. */
    @Synchronized
    fun merge(account: SavedAudioAccount, id: String, position: Long, completed: Boolean, updatedAt: Long) {
        val prefs = store(account)
        val changed = prefs.getLong("changed:$id", 0)
        if (changed > prefs.getLong("sent:$id", 0) && changed >= updatedAt) return
        prefs.edit().putLong("position:$id", if (completed) -1 else position).remove("changed:$id").remove("sent:$id").apply()
    }

    fun unsent(account: SavedAudioAccount): List<EpisodeCheckpoint> {
        val prefs = store(account)
        return linked(account).mapNotNull { (episodeId, id) ->
            val changed = prefs.getLong("changed:$id", 0)
            if (changed <= prefs.getLong("sent:$id", 0)) null
            else EpisodeCheckpoint(id, episodeId, prefs.getLong("position:$id", 0), changed)
        }
    }

    fun sent(account: SavedAudioAccount, checkpoint: EpisodeCheckpoint) {
        store(account).edit().putLong("sent:${checkpoint.trackId}", checkpoint.changedAt).apply()
    }
}
