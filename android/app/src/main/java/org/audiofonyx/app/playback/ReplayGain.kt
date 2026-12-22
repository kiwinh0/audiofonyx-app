package org.audiofonyx.app.playback

import androidx.media3.common.Metadata
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.id3.InternalFrame
import kotlin.math.pow

internal data class ReplayGainValues(
    val track: Double? = null,
    val album: Double? = null,
    val trackPeak: Double? = null,
    val albumPeak: Double? = null,
)

internal fun replayGainVolume(mode: ReplayGainMode, gain: ReplayGainValues): Float {
    val albumMode = mode == ReplayGainMode.Album && gain.album != null
    val db = when (mode) {
        ReplayGainMode.Off -> null
        ReplayGainMode.Track -> gain.track
        ReplayGainMode.Album -> gain.album ?: gain.track
    }?.takeIf(Double::isFinite) ?: return 1f
    val peak = (if (albumMode) gain.albumPeak ?: gain.trackPeak else gain.trackPeak)
        ?.takeIf { it.isFinite() && it > 0 }
    // Media3 volume is an attenuation control. Keep headroom on encoded peaks above full scale.
    return minOf(10.0.pow(db.coerceIn(-30.0, 0.0) / 20), peak?.let { 1 / it } ?: 1.0, 1.0).toFloat()
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun replayGainTags(metadata: Metadata): ReplayGainValues {
    val tags = mutableMapOf<String, Double>()
    for (index in 0 until metadata.length()) {
        val entry = metadata[index]
        val (key, value) = when (entry) {
            is VorbisComment -> entry.key to entry.value
            is TextInformationFrame -> entry.description to entry.values.firstOrNull()
            is InternalFrame -> if (entry.domain == "com.apple.iTunes") entry.description to entry.text else continue
            else -> continue
        }
        val name = key?.uppercase(java.util.Locale.ROOT) ?: continue
        val number = value?.trim()?.replace(Regex("""\s*dB$""", RegexOption.IGNORE_CASE), "")
            ?.toDoubleOrNull()?.takeIf(Double::isFinite) ?: continue
        tags[name] = number
    }
    fun gain(type: String) = tags["REPLAYGAIN_${type}_GAIN"] ?: tags["R128_${type}_GAIN"]?.let { it / 256 + 5 }
    return ReplayGainValues(gain("TRACK"), gain("ALBUM"), tags["REPLAYGAIN_TRACK_PEAK"], tags["REPLAYGAIN_ALBUM_PEAK"])
}


@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun androidx.media3.common.Tracks.readAudioMetadata(read: (Metadata) -> Unit) {
    for (group in groups) {
        if (group.type != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue
        for (index in 0 until group.length) {
            if (group.isTrackSelected(index)) group.getTrackFormat(index).metadata?.let(read)
        }
    }
}
