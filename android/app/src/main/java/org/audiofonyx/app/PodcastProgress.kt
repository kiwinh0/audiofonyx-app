package org.audiofonyx.app

internal val podcastSpeeds = listOf(.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
internal fun Float.speedLabel() = toString().removeSuffix(".0").replace('.', ',') + "×"

internal fun episodeProgressLabel(position: Long, duration: Long?): String =
    if (duration != null && duration > position) uiText(R.string.ui_episode_remaining, playbackTime(duration - position + 999))
    else uiText(R.string.ui_episode_continue, playbackTime(position))

/** Local episode checkpoints only; keys are scoped to this server account. */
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

    fun record(account: SavedAudioAccount, id: String, position: Long, completed: Boolean) {
        store(account).edit().putLong("position:$id", if (completed) -1 else position.coerceAtLeast(0)).apply()
    }
}
