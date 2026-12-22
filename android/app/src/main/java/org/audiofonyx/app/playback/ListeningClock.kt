package org.audiofonyx.app.playback

/**
 * Count elapsed time only when audio was playing and legitimately advanced.
 * Each selection (including automatic repeat) starts a separate occurrence.
 */
internal class ListeningClock {
    private var lastTime = 0L
    private var lastPosition = 0L
    private var active = false
    private var accumulated = 0L
    private var qualified = false

    fun reset() {
        active = false
        accumulated = 0L
        qualified = false
    }

    fun rebase(time: Long, position: Long, playing: Boolean) {
        lastTime = time
        lastPosition = position
        active = playing
    }

    fun sample(time: Long, position: Long, playing: Boolean, durationMs: Long?, speed: Float): Long? {
        val elapsed = time - lastTime
        val advanced = position - lastPosition
        // Discard large gaps (e.g. suspended process) and movements inconsistent with playback.
        if (active && elapsed in 1..2_000 && advanced > 0 && advanced <= elapsed * speed + 250) {
            accumulated += elapsed
        }
        rebase(time, position, playing)
        val threshold = if (durationMs != null && durationMs > 0) {
            minOf(30_000L, durationMs / 2 + durationMs % 2)
        } else 30_000L
        if (!qualified && accumulated >= threshold) {
            qualified = true
            return accumulated
        }
        return null
    }
}
