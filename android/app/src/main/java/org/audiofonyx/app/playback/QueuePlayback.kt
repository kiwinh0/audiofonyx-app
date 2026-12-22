package org.audiofonyx.app.playback

import androidx.media3.common.Player

internal fun Player.cycleQueueRepeat(): Boolean {
    if (!isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) return false
    repeatMode = when (repeatMode) {
        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
        else -> Player.REPEAT_MODE_OFF
    }
    return true
}

internal fun Player.toggleQueueShuffle(): Boolean {
    if (!isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) return false
    shuffleModeEnabled = !shuffleModeEnabled
    return true
}

internal fun Player.removeQueueItem(index: Int): Boolean {
    if (!isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) || index !in 0 until mediaItemCount) return false
    if (mediaItemCount == 1) pause()
    removeMediaItem(index)
    return true
}
