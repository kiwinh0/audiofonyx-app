package org.audiofonyx.app.playback

import org.audiofonyx.app.AppUiText
import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

/** The selected audio format can differ from both the library file and the quality preference. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Tracks.audioDescription(fallback: String? = null): String? {
    for (group in groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        val index = (0 until group.length).firstOrNull { group.isTrackSelected(it) } ?: continue
        val format = group.getTrackFormat(index)
        val codec = when (val mime = format.sampleMimeType) {
            "audio/mpeg" -> "MP3"
            "audio/mp4a-latm" -> "AAC"
            "audio/raw" -> "PCM"
            else -> mime?.substringAfter('/')?.removePrefix("x-")?.uppercase()
        }
        val rate = format.sampleRate.takeIf { it > 0 }?.let {
            val khz = java.text.NumberFormat.getNumberInstance(AppUiText.locale()).apply {
                maximumFractionDigits = 3
                isGroupingUsed = false
            }.format(java.math.BigDecimal.valueOf(it.toLong(), 3))
            "$khz kHz"
        }
        val channels = when (format.channelCount) {
            1 -> uiText(R.string.ui_mono)
            2 -> uiText(R.string.ui_stereo)
            in 3..Int.MAX_VALUE -> uiText(R.string.ui_audio_channels, format.channelCount)
            else -> null
        }
        val bitrate = format.averageBitrate.takeIf { it > 0 }?.let { "${(it + 500L) / 1000} kbps" } ?: fallback
        return listOfNotNull(codec, bitrate, rate, channels).joinToString(" · ").ifBlank { null }
    }
    return null
}
