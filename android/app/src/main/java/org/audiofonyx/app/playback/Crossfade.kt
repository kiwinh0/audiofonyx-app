package org.audiofonyx.app.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Metadata
import androidx.media3.common.Tracks
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

@UnstableApi
internal class Crossfade(
    private val player: ExoPlayer,
    private val createOverlay: () -> ExoPlayer,
    private val restoreVolume: () -> Unit,
    private val gain: () -> Float,
    private val overlayGain: (ReplayGainValues) -> Float,
) {
    private var overlay: ExoPlayer? = null
    private var staged: MediaItem? = null
    private var intervalStart = C.TIME_UNSET
    private var handingOff = false
    private var handoffDeadline = 0L
    private var handoffSeek = false
    private var incomingGain = 1f
    private var incomingTags = ReplayGainValues()
    private var activeDuration = 0L
    var durationMs = 0L
        set(value) {
            if (field == value) return
            field = value
            reset()
        }

    private val overlayListener = object : Player.Listener {
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) = reset()

        override fun onMetadata(metadata: Metadata) {
            val tags = replayGainTags(metadata)
            if (tags != ReplayGainValues()) incomingTags = tags
        }

        override fun onTracksChanged(tracks: Tracks) = tracks.readAudioMetadata(::onMetadata)
    }

    fun tick() {
        if (durationMs == 0L) return
        if (player.repeatMode == Player.REPEAT_MODE_ONE || player.playbackParameters.speed != 1f) {
            if (staged != null) reset()
            return
        }
        if (handingOff) {
            // Continue playing from the primary timeline after its seek has been applied.
            if (player.isPlaying || android.os.SystemClock.elapsedRealtime() >= handoffDeadline) reset()
            return
        }
        if (!player.isPlaying) {
            if (intervalStart != C.TIME_UNSET) reset()
            return
        }
        val duration = player.duration
        if (duration <= 0 || !player.hasNextMediaItem()) {
            if (staged != null) reset()
            return
        }
        val upcoming = player.getMediaItemAt(player.nextMediaItemIndex)
        val episode = androidx.media3.common.MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE
        if (player.currentMediaItem?.mediaMetadata?.mediaType == episode || upcoming.mediaMetadata.mediaType == episode) {
            if (staged != null) reset()
            return
        }
        fun converted(item: MediaItem?): Boolean {
            val uri = item?.localConfiguration?.uri ?: return false
            return uri.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME &&
                uri.host?.let(PreparedStreamRegistry::get)?.seekableMp3 == true
        }
        // Enabling crossfade does not reprepare an already selected queue.
        if (converted(player.currentMediaItem) || converted(upcoming)) {
            if (staged != null) reset()
            return
        }
        val fadeDuration = overlapDuration(durationMs, duration, upcoming.mediaMetadata.durationMs)
        if (fadeDuration == 0L) return
        val remaining = duration - player.currentPosition
        if (remaining > fadeDuration + PREPARE_AHEAD_MS) {
            if (staged != null) reset()
            return
        }

        val secondary = overlay ?: createOverlay().also {
            overlay = it
            it.addListener(overlayListener)
        }
        if (staged != upcoming) {
            reset()
            staged = upcoming
            secondary.volume = 0f
            secondary.setMediaItem(upcoming)
            secondary.prepare()
        }
        if (remaining > fadeDuration || remaining <= 0 || secondary.playbackState != Player.STATE_READY) {
            if (intervalStart != C.TIME_UNSET) reset()
            return
        }
        if (intervalStart == C.TIME_UNSET) {
            // Very late preparation should leave the normal gapless path in charge.
            if (remaining < MIN_OVERLAP_MS) return
            intervalStart = player.currentPosition
            activeDuration = remaining
            incomingGain = overlayGain(incomingTags)
            secondary.play()
        }
        val mix = fadeLevel(player.currentPosition - intervalStart, activeDuration)
        player.volume = mix.outgoing * gain()
        secondary.volume = mix.incoming * incomingGain
    }

    fun onTransition(item: MediaItem?, reason: Int) {
        val secondary = overlay
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && item == staged &&
            intervalStart != C.TIME_UNSET && secondary != null && secondary.isPlaying
        ) {
            val position = secondary.currentPosition
            handingOff = true
            handoffDeadline = android.os.SystemClock.elapsedRealtime() + HANDOFF_TIMEOUT_MS
            player.volume = 0f
            handoffSeek = true
            player.seekTo(position)
        } else {
            reset()
        }
    }

    fun onSeek(reason: Int) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) return
        if (handoffSeek) handoffSeek = false else reset()
    }

    fun onPlaybackChanged() {
        if (!player.playWhenReady || player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) reset()
    }

    fun reset() {
        staged = null
        intervalStart = C.TIME_UNSET
        handingOff = false
        handoffSeek = false
        activeDuration = 0
        incomingTags = ReplayGainValues()
        overlay?.run {
            volume = 0f
            stop()
            clearMediaItems()
        }
        restoreVolume()
    }

    fun release() {
        reset()
        overlay?.release()
        overlay = null
    }

    val controlsVolume: Boolean get() = intervalStart != C.TIME_UNSET || handingOff

    private companion object {
        const val HANDOFF_TIMEOUT_MS = 2_500L
        const val PREPARE_AHEAD_MS = 4_000L
        const val MIN_OVERLAP_MS = 300L
    }
}

