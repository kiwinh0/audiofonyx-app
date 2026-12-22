package org.audiofonyx.app.playback

import androidx.media3.common.Player

internal fun canReplaceActiveStream(playbackState: Int): Boolean =
    playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING
