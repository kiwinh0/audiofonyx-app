package org.audiofonyx.app.playback

import androidx.media3.common.Player

/** A paused READY item can switch, but stopping invalidates an in-flight switch. */
fun main() {
    check(canReplaceActiveStream(Player.STATE_READY))
    check(canReplaceActiveStream(Player.STATE_BUFFERING))
    check(!canReplaceActiveStream(Player.STATE_IDLE))
    check(!canReplaceActiveStream(Player.STATE_ENDED))
    println("Active-stream quality state checks passed.")
}
