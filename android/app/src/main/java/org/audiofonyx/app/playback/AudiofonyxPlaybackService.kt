package org.audiofonyx.app.playback

import org.audiofonyx.app.uiText

import android.util.Base64
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Tracks
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaConstants.EXTRA_KEY_MEDIA_ID
import androidx.media3.session.MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT
import androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE
import androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM
import androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE
import androidx.media3.session.MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
import androidx.media3.session.MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionError
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.audiofonyx.app.AudiofonyxApplication
import org.audiofonyx.app.LocalEpisodeProgress
import org.audiofonyx.app.podcastSpeeds
import org.audiofonyx.app.speedLabel
import org.audiofonyx.app.DownloadedLibrary
import org.audiofonyx.app.albumCount
import org.audiofonyx.app.albumPosition
import org.audiofonyx.app.albumDiscs
import org.audiofonyx.app.albumDisc
import org.audiofonyx.app.R
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.app.playbackTime
import org.audiofonyx.app.episodeProgressLabel
import org.audiofonyx.core.FfiRepeatMode
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
class AudiofonyxPlaybackService : MediaLibraryService() {
    private lateinit var player: ExoPlayer
    private lateinit var librarySession: MediaLibrarySession
    private lateinit var app: AudiofonyxApplication
    private val preparedStreamIds = mutableSetOf<String>()
    private lateinit var streamListener: Player.Listener
    private val checkpointHandler = Handler(Looper.getMainLooper())
    private var persistedQueue: SavedPlayback? = null
    private var persistedVersion = -1L
    private var offlineOrigin: OfflineOrigin? = null
    private var queueVersion = 0L
    private var importEpoch = 0L
    private val listeningClock = ListeningClock()
    private var listeningMediaId: String? = null
    private var sameOccurrenceReplacement: android.net.Uri? = null
    private val listeningTicker = object : Runnable {
        override fun run() {
            sampleListening()
            if (player.isPlaying) checkpointHandler.postDelayed(this, 500)
        }
    }
    private lateinit var episodeProgress: LocalEpisodeProgress
    private var embeddedGain = ReplayGainValues()
    private var replayGainMode = ReplayGainMode.Off
    private val mainEqualizer = PlaybackEqualizer()
    private val overlapEqualizer = PlaybackEqualizer()
    private lateinit var crossfade: Crossfade
    private val fadeTicker = object : Runnable {
        override fun run() {
            crossfade.tick()
            if (crossfade.durationMs > 0) checkpointHandler.postDelayed(this, 40)
        }
    }
    private val checkpointTicker = object : Runnable {
        override fun run() {
            if (player.isPlaying) checkpoint()
            checkpointHandler.postDelayed(this, 5_000)
        }
    }
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        app = application as AudiofonyxApplication
        player = createPlayer(mainEqualizer, manageFocus = true)
        crossfade = Crossfade(
            player,
            createOverlay = { createPlayer(overlapEqualizer, manageFocus = false) },
            restoreVolume = ::updateVolume,
            gain = ::currentGain,
            overlayGain = { tags -> replayGainVolume(replayGainMode, tags) },
        )
        player.setPauseAtEndOfMediaItems(false)
        SharedPlayerRegistry.attach(player) { checkpoint() }
        episodeProgress = LocalEpisodeProgress(app)
        val browser = AudioLibraryCallback(player, app, episodeProgress, serviceScope, { importEpoch }) { queueVersion }
        librarySession = MediaLibrarySession.Builder(this, player, browser)
            .setCommandButtonsForMediaItems(listOf(browser.removeQueueItemButton))
            .build()
        serviceScope.launch(Dispatchers.Main.immediate) {
            kotlinx.coroutines.flow.combine(app.connection, app.directoryRevision) { state, directory ->
                listOf(state.account, state.libraries, state.selectedLibraryId, state.offlineOnly, state.libraryRevision, directory)
            }.distinctUntilChanged().collect {
                browser.catalogChanged(librarySession)
                browser.refreshFavorite(librarySession)
            }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.downloads.storageRevision.collect {
                browser.downloadsChanged(librarySession)
            }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.playbackSettings.state.map { it.replayGain }.distinctUntilChanged().collect { mode ->
                replayGainMode = mode
                updateVolume()
            }
        }
        player.setPreloadConfiguration(ExoPlayer.PreloadConfiguration(PRELOAD_DURATION_US))
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.playbackSettings.state.map { it.crossfadeSeconds to it.equalizer }.distinctUntilChanged().collect { (seconds, curve) ->
                mainEqualizer.curve = curve
                overlapEqualizer.curve = curve
                if (crossfade.durationMs != seconds * 1_000L) {
                    crossfade.durationMs = seconds * 1_000L
                    checkpointHandler.removeCallbacks(fadeTicker)
                    if (seconds > 0) checkpointHandler.post(fadeTicker)
                }
            }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.localListening.version.collect { browser.historyChanged(librarySession) }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.playlistRevision.collect { browser.playlistsChanged(librarySession) }
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.favoriteRevision.collect {
                browser.favoritesChanged(librarySession)
            }
        }
        streamListener = object : Player.Listener {
            private var playlistChanged = false

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                // Source updates (e.g. duration discovery) keep the same queue and stream IDs.
                if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
                playlistChanged = true
                queueVersion++
                crossfade.reset()
                val current = (0 until player.mediaItemCount).mapNotNull { index ->
                    player.getMediaItemAt(index).localConfiguration?.uri
                        ?.takeIf { it.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME }
                        ?.host
                }.toSet()
                (preparedStreamIds - current).forEach(app::releasePreparedStream)
                preparedStreamIds.clear()
                preparedStreamIds.addAll(current)
                val queue = (0 until player.mediaItemCount).mapNotNull { index ->
                    app.trackForMediaId(player.getMediaItemAt(index).mediaId)
                }
                if (queue.size == player.mediaItemCount) {
                    runCatching { app.replaceRustQueue(queue, player.currentMediaItemIndex.coerceAtLeast(0)) }
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val account = app.state().account
                val track = mediaItem?.mediaId?.let(app::trackForMediaId)
                val speed = if (account != null && track != null && account.owns(track) && track.releaseKind == "podcast")
                    episodeProgress.speed(account, track.id) else 1f
                if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
                val refreshingSameOccurrence = reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                    mediaItem?.mediaId == listeningMediaId && sameOccurrenceReplacement != null &&
                    mediaItem?.localConfiguration?.uri == sameOccurrenceReplacement
                sameOccurrenceReplacement = null
                if (refreshingSameOccurrence) {
                    listeningClock.rebase(SystemClock.elapsedRealtime(), player.currentPosition, false)
                } else {
                    listeningClock.reset()
                }
                listeningMediaId = mediaItem?.mediaId
                embeddedGain = ReplayGainValues()
                crossfade.onTransition(mediaItem, reason)
                updateVolume()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                val account = app.state().account ?: return
                val track = player.currentMediaItem?.mediaId?.let(app::trackForMediaId) ?: return
                if (account.owns(track) && track.releaseKind == "podcast") episodeProgress.saveSpeed(account, track.id, playbackParameters.speed)
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                crossfade.onSeek(reason)
                if (oldPosition.mediaItem?.mediaId == listeningMediaId) {
                    sampleListening(listeningMediaId, oldPosition.positionMs, false)
                    listeningClock.rebase(SystemClock.elapsedRealtime(), newPosition.positionMs, false)
                }
                val oldTrack = oldPosition.mediaItem?.mediaId?.let(app::trackForMediaId)
                val account = app.state().account
                if (oldTrack != null && account != null && account.owns(oldTrack) &&
                    oldTrack.releaseKind == "podcast" && !SharedPlayerRegistry.isClearingForAccountChange) {
                    val finished = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                    if (finished || oldPosition.positionMs > 0 && oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId) {
                        episodeProgress.record(account, oldTrack.id, oldTrack.episodeId, oldPosition.positionMs, finished)
                        app.episodeProgressChanged(account)
                        podcastCheckpoint = null
                    }
                }
            }

            override fun onMetadata(metadata: Metadata) {
                val gain = replayGainTags(metadata)
                if (gain != ReplayGainValues()) {
                    embeddedGain = gain
                    updateVolume()
                }
            }

            override fun onTracksChanged(tracks: Tracks) = tracks.readAudioMetadata(::onMetadata)

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED) || playlistChanged ||
                    (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                        !canReplaceActiveStream(player.playbackState))) importEpoch++
                if (events.containsAny(Player.EVENT_TRACKS_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_STATE_CHANGED)) {
                    val item = player.currentMediaItem
                    val stream = item?.localConfiguration?.uri
                        ?.takeIf { it.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME }
                        ?.host?.let(PreparedStreamRegistry::get)
                    val quality = stream?.quality(player.duration)
                        ?: item?.mediaMetadata?.extras?.getString("audiofonyx.quality")
                    val format = if (player.playbackState == Player.STATE_READY)
                        player.currentTracks.audioDescription(quality) else null
                    app.updateSource(item?.mediaId, item?.localConfiguration?.uri?.scheme == "file", format)
                }
                if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) {
                    crossfade.onPlaybackChanged()
                }
                val changed = playlistChanged
                playlistChanged = false
                val selectionChanged = changed || events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)
                val orderChanged = selectionChanged || events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)
                if (events.contains(Player.EVENT_PLAYER_ERROR)) {
                    crossfade.reset()
                    if (player.playerError != null) app.askForConsentIfMissing()
                }
                if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_PLAYBACK_PARAMETERS_CHANGED)) {
                    sampleListening()
                    checkpointHandler.removeCallbacks(listeningTicker)
                    if (player.isPlaying) checkpointHandler.postDelayed(listeningTicker, 500)
                }
                val index = player.currentMediaItemIndex
                if (events.contains(Player.EVENT_REPEAT_MODE_CHANGED) && player.mediaItemCount > 0) {
                    runCatching {
                        app.core.setRepeatMode(when (player.repeatMode) {
                            Player.REPEAT_MODE_ONE -> FfiRepeatMode.ONE
                            Player.REPEAT_MODE_ALL -> FfiRepeatMode.ALL
                            else -> FfiRepeatMode.OFF
                        })
                    }
                }
                if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) && index >= 0) {
                    runCatching { app.core.selectQueueItem(index.toUInt()) }
                }
                if (events.containsAny(
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                    )
                ) {
                    val switching = SharedPlayerRegistry.isClearingForAccountChange
                    if (switching || player.mediaItemCount == 0) {
                        val account = app.state().account
                        val prior = persistedQueue
                        if (!switching && account != null && prior != null && account.owns(prior.currentTrack)) {
                            app.playbackResume.clear(account)
                        }
                        persistedQueue = null
                        offlineOrigin = null
                        podcastCheckpoint = null
                    } else {
                        checkpoint()
                    }
                }
                if (selectionChanged) browser.refreshFavorite(librarySession)
                if (selectionChanged || events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED))
                    browser.updatePlaybackButtons(librarySession)
                if (orderChanged || events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) {
                    browser.queueChanged(librarySession)
                }
            }
        }
        player.addListener(streamListener)
        serviceScope.launch(Dispatchers.Main.immediate) {
            app.playbackSettings.qualityChanges.collect(::applyCurrentStreamQuality)
        }
        checkpointHandler.postDelayed(checkpointTicker, 5_000)
        serviceScope.launch { runCatching { app.ensureConnected() } }
    }

    private suspend fun applyCurrentStreamQuality(change: ExplicitQualityChange) {
        val settings = app.playbackSettings
        if (settings.isMobile() != change.mobile) return
        val account = app.state().account?.takeIf {
            !app.state().offlineOnly && it.credentialReference == change.credentialReference
        } ?: return
        val item = player.currentMediaItem ?: return
        val uri = item.localConfiguration?.uri ?: return
        if (uri.scheme != AudiofonyxStreamDataSource.STREAM_SCHEME ||
            settings.state.value.crossfadeSeconds != 0 ||
            !canReplaceActiveStream(player.playbackState)) return
        val originalId = uri.host ?: return
        val current = PreparedStreamRegistry.get(originalId) ?: return
        val track = app.trackForMediaId(item.mediaId)?.takeIf(account::owns) ?: return
        if (track.releaseKind == "podcast") return
        val convert = change.quality == StreamingQuality.Compact
        if (current.seekableMp3 == convert) return

        val epoch = importEpoch
        val index = player.currentMediaItemIndex
        val playWhenReady = player.playWhenReady
        fun stillCurrent() = app.state().account == account && !app.state().offlineOnly &&
            settings.isMobile() == change.mobile && settings.currentQuality() == change.quality &&
            settings.state.value.crossfadeSeconds == 0 && importEpoch == epoch &&
            player.currentMediaItemIndex == index && player.currentMediaItem?.localConfiguration?.uri == uri &&
            player.playWhenReady == playWhenReady && canReplaceActiveStream(player.playbackState)
        var replacementId: String? = null
        var installed = false
        try {
            val replacement = app.prepareTrack(track, forceOriginal = !convert)
            val nextUri = replacement.localConfiguration?.uri
                ?.takeIf { it.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME } ?: return
            val streamId = nextUri.host ?: return
            replacementId = streamId
            val prepared = PreparedStreamRegistry.get(streamId) ?: return
            if (prepared.seekableMp3 != convert || !stillCurrent()) return
            // Resolve and validate the representation before touching the active player.
            // A one-byte range uses the same authenticated, pinned Media3 data source.
            val available = withContext(Dispatchers.IO) {
                val source = AudiofonyxStreamDataSource(
                    DefaultDataSource.Factory(this@AudiofonyxPlaybackService), PreparedStreamRegistry,
                ).createDataSource()
                try {
                    val request = androidx.media3.datasource.DataSpec.Builder()
                        .setUri(nextUri).setPosition(0).setLength(1).build()
                    source.open(request)
                    source.read(ByteArray(1), 0, 1) == 1
                } finally {
                    source.close()
                }
            }
            if (!available || !stillCurrent()) return
            val position = player.currentPosition.coerceAtLeast(0)
            sampleListening()
            sameOccurrenceReplacement = nextUri
            player.replaceMediaItem(index, replacement)
            installed = true
            player.seekTo(index, position)
            // The currently selected item changes, not the queue order or play intent.
            PreparedStreamRegistry.remove(originalId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Preflight failures leave the original intact; a later reopen can still fail normally.
        } finally {
            if (!installed) {
                replacementId?.let(PreparedStreamRegistry::remove)
            }
        }
    }

    private fun sampleListening(
        mediaId: String? = player.currentMediaItem?.mediaId,
        position: Long = player.currentPosition,
        playing: Boolean = player.isPlaying,
    ) {
        val account = app.state().account
        val track = mediaId?.let(app::trackForMediaId)
        if (account == null || track == null || !account.owns(track) || SharedPlayerRegistry.isClearingForAccountChange) {
            listeningClock.reset()
            listeningMediaId = null
            return
        }
        if (listeningMediaId != mediaId) {
            listeningClock.reset()
            listeningMediaId = mediaId
        }
        val durationMs = track.durationSeconds?.takeIf { it.isFinite() && it > 0 }
            ?.let { kotlin.math.round(it * 1_000).toLong() }
        val played = listeningClock.sample(SystemClock.elapsedRealtime(), position, playing,
            durationMs, player.playbackParameters.speed)
        if (played != null) app.recordQualifiedPlay(account, track, played)
    }

    private fun createPlayer(equalizer: PlaybackEqualizer, manageFocus: Boolean): ExoPlayer {
        val renderer = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink = DefaultAudioSink.Builder(context)
                .setAudioProcessors(arrayOf(equalizer))
                .build()
        }
        val dataSourceFactory = AudiofonyxStreamDataSource(DefaultDataSource.Factory(this), PreparedStreamRegistry)
        val extractors = object : androidx.media3.extractor.ExtractorsFactory {
            private val original = androidx.media3.extractor.DefaultExtractorsFactory()
            private val mp3 = androidx.media3.extractor.DefaultExtractorsFactory().setMp3ExtractorFlags(
                androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING,
            )
            override fun createExtractors() = original.createExtractors()
            override fun createExtractors(uri: android.net.Uri, headers: Map<String, List<String>>):
                Array<androidx.media3.extractor.Extractor> {
                // Progressive sources may report the resolved HTTP URI rather than the opaque item URI.
                val optimized = if (uri.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME) {
                    uri.host?.let(PreparedStreamRegistry::get)?.seekableMp3 == true
                } else {
                    uri.scheme in setOf("https", "http") && uri.path.orEmpty().contains("/api/v1/library/tracks/") &&
                        uri.getQueryParameter("seekable") == "1" && uri.getQueryParameter("format") == "mp3"
                }
                return (if (optimized) mp3 else original).createExtractors(uri, headers)
            }
        }
        return ExoPlayer.Builder(this, renderer)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory, extractors))
            .setAudioAttributes(AudioAttributes.DEFAULT, manageFocus)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    private fun currentGain(): Float = replayGainVolume(replayGainMode, embeddedGain)

    private fun updateVolume() {
        if (!crossfade.controlsVolume) player.volume = currentGain()
    }

    private companion object {
        const val PRELOAD_DURATION_US = 5_000_000L
    }

    private var podcastCheckpoint: Pair<String, Long>? = null

    private fun checkpoint() {
        val account = app.state().account ?: return
        val index = player.currentMediaItemIndex
        if (index !in 0 until player.mediaItemCount) return
        val previous = persistedQueue
        val tracks = if (previous != null && persistedVersion == queueVersion &&
            account.owns(previous.currentTrack)) {
            previous.tracks
        } else {
            val count = player.mediaItemCount
            val first = player.getMediaItemAt(0).localConfiguration?.tag as? OfflineSlot
            var source = first?.origin?.takeIf { it.positions.size == count }
            val rows = List(count) { position ->
                val item = player.getMediaItemAt(position)
                val track = app.trackForMediaId(item.mediaId) ?: return
                if (!account.owns(track)) return
                val slot = item.localConfiguration?.tag as? OfflineSlot
                if (slot == null || slot.origin !== source || slot.index != position ||
                    slot.origin.tracks[slot.origin.positions[position]].id != track.id) source = null
                track
            }
            offlineOrigin = source
            persistedVersion = queueVersion
            source?.tracks ?: rows
        }
        val originalIndex = offlineOrigin?.positions?.get(index) ?: index
        val position = if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition.coerceAtLeast(0L)
        val snapshot = SavedPlayback(tracks, originalIndex, position, player.repeatMode, player.shuffleModeEnabled)
        val episode = snapshot.currentTrack
        if (account.owns(episode) && episode.releaseKind == "podcast") {
            val ended = player.playbackState == Player.STATE_ENDED
            val key = player.getMediaItemAt(index).mediaId to (if (ended) -1L else if (player.isPlaying) position / 15000 else -position - 2)
            if (key != podcastCheckpoint && (ended || position > 0 && player.playbackState == Player.STATE_READY)) {
                podcastCheckpoint = key
                episodeProgress.record(account, episode.id, episode.episodeId, position, ended)
                app.episodeProgressChanged(account)
            }
        } else podcastCheckpoint = null
        if (snapshot != persistedQueue) {
            app.playbackResume.save(account, snapshot)
            persistedQueue = snapshot
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = librarySession

    override fun onDestroy() {
        sampleListening(playing = false)
        checkpointHandler.removeCallbacks(listeningTicker)
        checkpointHandler.removeCallbacks(checkpointTicker)
        checkpointHandler.removeCallbacks(fadeTicker)
        app.updateSource(null, false)
        app.updateUpcoming(null)
        crossfade.release()
        checkpoint()
        serviceScope.cancel()
        librarySession.release()
        player.removeListener(streamListener)
        preparedStreamIds.forEach(app::releasePreparedStream)
        preparedStreamIds.clear()
        SharedPlayerRegistry.detach(player)
        player.release()
        super.onDestroy()
    }

    private class AudioLibraryCallback(
        private val player: ExoPlayer,
        private val app: AudiofonyxApplication,
        private val episodeProgress: LocalEpisodeProgress,
        private val scope: CoroutineScope,
        private val importEpoch: () -> Long,
        private val queueVersion: () -> Long,
    ) : MediaLibrarySession.Callback {
        private val voiceSearch = VoiceSearch(app)
        private val carCatalog = CarCatalog(app)
        private val sections = mapOf(
            ARTISTS_ID to R.string.ui_artists,
            ALBUMS_ID to R.string.ui_albums,
            SONGS_ID to R.string.ui_songs,
            PLAYLISTS_ID to R.string.ui_playlists,
            SMART_LISTS_ID to R.string.ui_mixes,
            QUEUE_ID to R.string.ui_queue_current,
        )

        private val scopedFolders = java.util.concurrent.ConcurrentHashMap<String, MediaItem>()
        private val collectionTracks = java.util.concurrent.ConcurrentHashMap<String, CollectionTrack>()
        private val queueSessionId = java.util.UUID.randomUUID().toString()
        // Accessed only on the player thread, like the underlying queue.
        private val openQueueRanges = mutableSetOf<String>()
        private var notifiedQueueVersion = 0L
        private var notifiedQueueIndex = C.INDEX_UNSET
        private data class QueuePreview(val account: SavedAudioAccount, val detail: String)
        @Volatile private var queuePreview: QueuePreview? = null
        private var upcomingIndex = C.INDEX_UNSET
        private var playbackButtons = emptyList<CommandButton>()
        private val removeQueueItemCommand = SessionCommand(REMOVE_QUEUE_ITEM, Bundle.EMPTY)
        private val removeCurrentCommand = SessionCommand("org.audiofonyx.app.REMOVE_CURRENT_QUEUE_ITEM", Bundle.EMPTY)
        val removeQueueItemButton: CommandButton get() = CommandButton.Builder(CommandButton.ICON_QUEUE_REMOVE)
            .setSessionCommand(removeQueueItemCommand)
            .setDisplayName(uiText(R.string.car_remove_queue_item))
            .setIconUri(Uri.Builder()
                .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
                .authority(app.packageName)
                .appendPath(R.drawable.ic_queue_remove.toString())
                .build())
            .build()
        private val removeCurrentButton: CommandButton get() = CommandButton.Builder(CommandButton.ICON_QUEUE_REMOVE)
            .setSessionCommand(removeCurrentCommand)
            .setDisplayName(uiText(R.string.car_remove_current_queue_item))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        private val addFavoriteCommand = SessionCommand("org.audiofonyx.app.ADD_FAVORITE", Bundle.EMPTY)
        private val removeFavoriteCommand = SessionCommand("org.audiofonyx.app.REMOVE_FAVORITE", Bundle.EMPTY)
        private val addFavoriteButton: CommandButton get() = CommandButton.Builder(CommandButton.ICON_HEART_UNFILLED)
            .setSessionCommand(addFavoriteCommand)
            .setDisplayName(uiText(R.string.car_add_favorite))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        private val removeFavoriteButton: CommandButton get() = CommandButton.Builder(CommandButton.ICON_HEART_FILLED)
            .setSessionCommand(removeFavoriteCommand)
            .setDisplayName(uiText(R.string.car_remove_favorite))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()
        private val speedCommand = SessionCommand("org.audiofonyx.app.PODCAST_SPEED", Bundle.EMPTY)
        private val backCommand = SessionCommand("org.audiofonyx.app.PODCAST_BACK", Bundle.EMPTY)
        private val forwardCommand = SessionCommand("org.audiofonyx.app.PODCAST_FORWARD", Bundle.EMPTY)

        private fun isEpisode() = player.currentMediaItem?.mediaMetadata?.mediaType ==
            androidx.media3.common.MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE

        private fun podcastButton(command: SessionCommand, icon: Int, label: String) =
            CommandButton.Builder(icon).setSessionCommand(command).setDisplayName(label)
                .setSlots(CommandButton.SLOT_OVERFLOW).build()

        private val shuffleCommand = SessionCommand("org.audiofonyx.app.TOGGLE_SHUFFLE", Bundle.EMPTY)
        private val repeatCommand = SessionCommand("org.audiofonyx.app.CYCLE_REPEAT", Bundle.EMPTY)
        private val shuffleOff: CommandButton get() = modeButton(shuffleCommand, CommandButton.ICON_SHUFFLE_OFF, R.string.car_shuffle_off)
        private val shuffleOn: CommandButton get() = modeButton(shuffleCommand, CommandButton.ICON_SHUFFLE_ON, R.string.car_shuffle_on)
        private val repeatOff: CommandButton get() = modeButton(repeatCommand, CommandButton.ICON_REPEAT_OFF, R.string.car_repeat_off)
        private val repeatAll: CommandButton get() = modeButton(repeatCommand, CommandButton.ICON_REPEAT_ALL, R.string.car_repeat_all)
        private val repeatOne: CommandButton get() = modeButton(repeatCommand, CommandButton.ICON_REPEAT_ONE, R.string.car_repeat_one)

        private fun modeButton(command: SessionCommand, icon: Int, label: Int): CommandButton =
            CommandButton.Builder(icon)
                .setSessionCommand(command)
                .setDisplayName(uiText(label))
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build()

        private data class FavoriteTarget(val account: SavedAudioAccount, val track: FfiTrack)

        private var favoriteTarget: FavoriteTarget? = null
        private var isFavorite: Boolean? = null
        private var favoriteLookup: Job? = null
        private var favoriteWriteInProgress = false

        private data class QueueImport(
            val controller: MediaSession.ControllerInfo,
            val account: SavedAudioAccount,
            val source: org.audiofonyx.core.FfiAudiofonyxDeviceQueue,
            val destinationRevision: Long,
            val epoch: Long,
            val token: String,
            val expiresAt: Long,
        )

        private var confirmation: QueueImport? = null

        private fun ownController(controller: MediaSession.ControllerInfo) =
            controller.packageName == app.packageName && controller.uid == app.applicationInfo.uid

        private fun stillCurrent(account: SavedAudioAccount, epoch: Long) =
            app.state().account == account && !app.state().offlineOnly &&
                !player.playWhenReady && importEpoch() == epoch

        private fun queueImportCommand(
            controller: MediaSession.ControllerInfo, command: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> = scope.future(Dispatchers.Main.immediate) {
            val rejected = SessionResult(SessionError.ERROR_INVALID_STATE)
            if (!ownController(controller)) return@future SessionResult(SessionError.ERROR_PERMISSION_DENIED)
            val account = app.state().account ?: return@future rejected
            if (account.remoteServerId.isBlank() || player.playWhenReady || app.state().offlineOnly) return@future rejected
            var prepared: List<MediaItem> = emptyList()
            var installed = false
            try {
                if (command == DeviceQueueCommands.Preview) {
                    confirmation = null
                    val epoch = importEpoch()
                    val sourceId = args.getString("source_id") ?: return@future rejected
                    val revision = args.getLong("source_revision", -1)
                    if (sourceId == app.queueDeviceId || revision <= 0 ||
                        !app.deviceQueuesFor(account).copySupported) return@future rejected
                    val source = app.deviceQueueFor(account, sourceId)
                    val destination = app.deviceQueueFor(account, app.queueDeviceId)
                    val index = selectedQueueIndex(source.trackIds, source.currentId, source.currentIndex)
                    if (!stillCurrent(account, epoch) || source.revision != revision ||
                        index < 0 || source.trackIds.size > 100 ||
                        (source.nowPlayingId.isNotBlank() && source.nowPlayingId != source.currentId) ||
                        source.positionMs > Long.MAX_VALUE.toULong()) return@future rejected
                    val current = app.deviceQueueTrack(account, source.currentId)
                    if (!stillCurrent(account, epoch)) return@future rejected
                    val token = java.util.UUID.randomUUID().toString()
                    confirmation = QueueImport(controller, account, source, destination.revision, epoch, token,
                        SystemClock.elapsedRealtime() + 60_000)
                    return@future SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                        putString("confirmation", token)
                        putInt("track_count", source.trackIds.size)
                        putInt("current_index", index)
                        putString("current_title", current.title)
                        putLong("position_ms", source.positionMs.toLong())
                    })
                }
                val accepted = confirmation ?: return@future rejected
                if (accepted.token != args.getString("confirmation") || accepted.controller != controller) return@future rejected
                confirmation = null
                fun valid() = accepted.account == account && stillCurrent(account, accepted.epoch) &&
                    SystemClock.elapsedRealtime() <= accepted.expiresAt
                if (!valid()) return@future rejected
                val source = accepted.source
                val ids = source.trackIds
                val index = selectedQueueIndex(ids, source.currentId, source.currentIndex)
                if (index < 0) return@future rejected
                // Fetch each ID once, but preserve all occurrences and the server order.
                val byId = mutableMapOf<String, FfiTrack>()
                for (batch in ids.distinct().chunked(4)) {
                    check(valid())
                    val tracks = coroutineScope { batch.map { id ->
                        async { id to app.deviceQueueTrack(account, id) }
                    }.awaitAll() }
                    byId.putAll(tracks)
                }
                val current = checkNotNull(byId[ids[index]])
                val duration = current.durationSeconds
                if (duration != null && duration.isFinite() && duration > 0 &&
                    source.positionMs.toDouble() > kotlin.math.round(duration * 1_000)) return@future rejected
                prepared = prepareTracks(ids.map(byId::getValue), forceOriginal = true)
                if (!valid()) return@future rejected
                val result = app.copyDeviceQueue(account, source.deviceId, source.revision, accepted.destinationRevision)
                if (result !is org.audiofonyx.core.FfiAudiofonyxQueueCopyResult.Copied || !valid()) return@future rejected
                val returned = result.queue
                if (returned.trackIds != ids || returned.currentId != source.currentId ||
                    selectedQueueIndex(returned.trackIds, returned.currentId, returned.currentIndex) != index ||
                    returned.positionMs != source.positionMs) return@future rejected
                // Bypass voice/podcast resume resolution. This explicit position wins.
                player.pause()
                player.setMediaItems(prepared, index, returned.positionMs.toLong())
                installed = true
                player.prepare()
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                rejected
            } finally {
                if (!installed) release(prepared)
            }
        }

        private fun publishQueueCommand(controller: MediaSession.ControllerInfo): ListenableFuture<SessionResult> =
            scope.future(Dispatchers.Main.immediate) {
                val rejected = SessionResult(SessionError.ERROR_INVALID_STATE)
                if (!ownController(controller)) return@future SessionResult(SessionError.ERROR_PERMISSION_DENIED)
                val account = app.state().account ?: return@future rejected
                if (account.remoteServerId.isBlank() || app.state().offlineOnly ||
                    player.mediaItemCount !in 1..100 || player.isPlayingAd) return@future rejected
                val epoch = importEpoch()
                val index = player.currentMediaItemIndex
                val position = player.currentPosition.coerceAtLeast(0)
                val tracks = (0 until player.mediaItemCount).map { offset ->
                    app.trackForMediaId(player.getMediaItemAt(offset).mediaId)?.takeIf(account::owns)
                        ?: return@future rejected
                }
                if (index !in tracks.indices) return@future rejected
                try {
                    if (!app.deviceQueuesFor(account).publishGuarded) return@future rejected
                    val destination = app.deviceQueueFor(account, app.queueDeviceId)
                    if (app.state().account != account || app.state().offlineOnly || importEpoch() != epoch) return@future rejected
                    val outcome = app.publishDeviceQueue(account, destination.revision, tracks, index, position)
                    if (outcome !is org.audiofonyx.core.FfiAudiofonyxQueuePublishResult.Published ||
                        outcome.queue.currentIndex != index.toUInt() ||
                        outcome.queue.trackIds != tracks.map { it.id } ||
                        outcome.queue.positionMs != position.toULong()) return@future rejected
                    SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply {
                        putInt("track_count", tracks.size)
                        putInt("current_index", index)
                        putLong("position_ms", position)
                    })
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    rejected
                }
            }

        private fun isCarController(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
            session.isAutoCompanionController(controller) || session.isAutomotiveController(controller)

        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<ConnectionResult> {
            val isCar = isCarController(session, controller)
            val isNotification = session.isMediaNotificationController(controller)
            val isOwnApp = controller.packageName == app.packageName && controller.uid == app.applicationInfo.uid
            // The browser exposes account-scoped media, not a public catalog.
            if (!isOwnApp && !controller.isTrusted && !isCar && !isNotification) {
                return Futures.immediateFuture(ConnectionResult.reject())
            }
            val result = ConnectionResult.AcceptedResultBuilder(session, controller)
            if (isOwnApp) result.setAvailableSessionCommands(
                ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                    .add(DeviceQueueCommands.Preview).add(DeviceQueueCommands.Copy).add(DeviceQueueCommands.Save).build(),
            )
            if (isCar || isNotification) {
                val commands = ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                    .add(removeCurrentCommand)
                    .add(addFavoriteCommand)
                    .add(removeFavoriteCommand)
                    .add(shuffleCommand)
                    .add(repeatCommand)
                    .add(speedCommand).add(backCommand).add(forwardCommand)
                if (isCar) commands.add(removeQueueItemCommand)
                result.setAvailableSessionCommands(commands.build())
            }
            return Futures.immediateFuture(result.build())
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand == DeviceQueueCommands.Save) return publishQueueCommand(controller)
            if (customCommand == DeviceQueueCommands.Preview || customCommand == DeviceQueueCommands.Copy) {
                return queueImportCommand(controller, customCommand, args)
            }
            val isCar = isCarController(session, controller)
            val canControlPlayback = isCar || session.isMediaNotificationController(controller)
            if (canControlPlayback && (customCommand == addFavoriteCommand || customCommand == removeFavoriteCommand)) {
                return changeFavorite(session, favorite = customCommand == addFavoriteCommand)
            }
            val code = when {
                customCommand == removeQueueItemCommand && isCar ->
                    removeQueuedItem(args.getString(EXTRA_KEY_MEDIA_ID)?.let(::queueIndex))
                customCommand == removeCurrentCommand && canControlPlayback ->
                    removeQueuedItem(player.currentMediaItemIndex)
                customCommand == speedCommand && canControlPlayback && isEpisode() ->
                    playbackModeResult {
                        val index = podcastSpeeds.indexOf(player.playbackParameters.speed)
                        player.setPlaybackSpeed(podcastSpeeds[(index + 1) % podcastSpeeds.size])
                        true
                    }
                (customCommand == backCommand || customCommand == forwardCommand) && canControlPlayback && isEpisode() ->
                    playbackModeResult {
                        if (!player.isCurrentMediaItemSeekable || player.duration <= 0) false
                        else {
                            val delta = if (customCommand == backCommand) -15000L else 30000L
                            player.seekTo((player.currentPosition + delta).coerceIn(0L, player.duration))
                            true
                        }
                    }
                customCommand == shuffleCommand && canControlPlayback ->
                    playbackModeResult { player.toggleQueueShuffle() }
                customCommand == repeatCommand && canControlPlayback ->
                    playbackModeResult { player.cycleQueueRepeat() }
                else -> SessionResult.RESULT_ERROR_NOT_SUPPORTED
            }
            return Futures.immediateFuture(SessionResult(code))
        }

        private inline fun playbackModeResult(change: () -> Boolean): Int =
            if (queuedItemBelongsToAccount(player.currentMediaItemIndex) && change()) SessionResult.RESULT_SUCCESS
            else SessionError.ERROR_INVALID_STATE

        private fun removeQueuedItem(index: Int?): Int =
            if (index != null && queuedItemBelongsToAccount(index) && player.removeQueueItem(index)) {
                SessionResult.RESULT_SUCCESS
            } else SessionResult.RESULT_ERROR_BAD_VALUE

        private fun currentFavoriteTarget(): FavoriteTarget? {
            val connection = app.state()
            val account = connection.account ?: return null
            if (connection.offlineOnly) return null
            val track = player.currentMediaItem?.mediaId?.let(app::trackForMediaId) ?: return null
            if (track.releaseKind == "podcast") return null
            return FavoriteTarget(account, track).takeIf { account.owns(track) }
        }

        fun refreshFavorite(session: MediaSession, force: Boolean = false) {
            val target = currentFavoriteTarget()
            if (!force && target == favoriteTarget) return
            favoriteLookup?.cancel()
            if (target != favoriteTarget) isFavorite = null
            favoriteTarget = target
            updatePlaybackButtons(session)
            if (target == null) return
            favoriteLookup = scope.launch(Dispatchers.Main.immediate) {
                val favorite = try {
                    app.trackFavorite(target.account, target.track)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@launch
                }
                if (target == currentFavoriteTarget()) {
                    isFavorite = favorite
                    updatePlaybackButtons(session)
                }
            }
        }

        private fun changeFavorite(session: MediaSession, favorite: Boolean): ListenableFuture<SessionResult> {
            val target = currentFavoriteTarget()
            if (target == null || target != favoriteTarget || isFavorite == null || favoriteWriteInProgress) {
                return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
            }
            if (isFavorite == favorite) return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            return scope.future(Dispatchers.Main.immediate) {
                if (favoriteWriteInProgress || target != currentFavoriteTarget()) {
                    return@future SessionResult(SessionError.ERROR_INVALID_STATE)
                }
                favoriteWriteInProgress = true
                try {
                    app.setTrackFavorite(target.account, target.track, favorite)
                    if (target == currentFavoriteTarget()) {
                        isFavorite = favorite
                        updatePlaybackButtons(session)
                    }
                    SessionResult(SessionResult.RESULT_SUCCESS)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    SessionResult(SessionError.ERROR_IO)
                } finally {
                    favoriteWriteInProgress = false
                }
            }
        }

        private data class CollectionTrack(
            val track: FfiTrack,
            val parent: String,
            val start: UInt,
            val position: Int,
            val downloaded: Boolean = false,
            val album: Boolean = false,
        )

        /** Rebuilds a row that the car remembers from before this process started. */
        private suspend fun findCollectionTrack(mediaId: String): CollectionTrack? {
            collectionTracks[mediaId]?.let { return it }
            val row = parseCollectionMediaId(mediaId) ?: return null
            val track = app.findTrack(row.trackMediaId) ?: return null
            val account = app.state().account?.takeIf { it.owns(track) } ?: return null
            val id = scopedId(account, row.parent) ?: return null
            val branch = if (row.parent.startsWith(BRANCH_PREFIX)) CarBranch.decode(id) else null
            return CollectionTrack(track, row.parent, row.start, row.position,
                downloaded = branch?.downloads == true || app.state().offlineOnly,
                album = branch?.isAlbum ?: row.parent.startsWith(ALBUM_PREFIX),
            ).also { collectionTracks[mediaId] = it }
        }

        fun catalogChanged(session: MediaLibrarySession) {
            val account = app.state().account
            collectionTracks.entries.removeIf { account?.owns(it.value.track) != true }
            carCatalog.invalidate()
            val obsolete = scopedFolders.keys.filter { id -> app.state().account?.let { scopedId(it, id) } == null }
            for (id in obsolete) {
                scopedFolders.remove(id)
                session.notifyChildrenChanged(id, 0, null)
            }
            scopedFolders.keys.filter { it.startsWith(LIBRARY_PREFIX) || it.startsWith(BRANCH_PREFIX) || it.startsWith(ALBUM_PREFIX) ||
                it.startsWith(FAVORITES_PAGE_PREFIX) }
                .forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            session.notifyChildrenChanged(ROOT_ID, Int.MAX_VALUE, null)
            for (tab in CarHomeTab.entries) {
                session.notifyChildrenChanged(tab.mediaId, Int.MAX_VALUE, null)
            }
            for (id in sections.keys - QUEUE_ID) {
                session.notifyChildrenChanged(id, Int.MAX_VALUE, null)
            }
        }

        fun playlistsChanged(session: MediaLibrarySession) {
            collectionTracks.entries.removeIf { it.value.parent.startsWith(PLAYLIST_PREFIX) }
            session.notifyChildrenChanged(PLAYLISTS_ID, Int.MAX_VALUE, null)
            for (id in scopedFolders.keys.filter { it.startsWith(PLAYLIST_PREFIX) || it.startsWith(PLAYLIST_PAGE_PREFIX) }) {
                session.notifyChildrenChanged(id, Int.MAX_VALUE, null)
            }
        }

        fun smartListsChanged(session: MediaLibrarySession) {
            session.notifyChildrenChanged(SMART_LISTS_ID, Int.MAX_VALUE, null)
        }

        private fun refreshFavoritePages(session: MediaLibrarySession) {
            session.notifyChildrenChanged(CarHomeTab.Favorites.mediaId, Int.MAX_VALUE, null)
            for (folder in scopedFolders.keys) {
                if (folder.startsWith(FAVORITES_PAGE_PREFIX)) session.notifyChildrenChanged(folder, Int.MAX_VALUE, null)
            }
        }

        fun favoritesChanged(session: MediaLibrarySession) {
            refreshFavoritePages(session)
            smartListsChanged(session)
            refreshFavorite(session, force = true)
        }

        fun downloadsChanged(session: MediaLibrarySession) {
            session.notifyChildrenChanged(CarHomeTab.Downloads.mediaId, Int.MAX_VALUE, null)
            val account = app.state().account
            val offline = app.state().offlineOnly
            if (account != null) {
                session.notifyChildrenChanged(PODCASTS_ID, Int.MAX_VALUE, null)
                scopedFolders.keys.filter { it.startsWith(SHOW_PREFIX) || it.startsWith(LOCAL_SHOW_PREFIX) }.forEach {
                    session.notifyChildrenChanged(it, Int.MAX_VALUE, null)
                }
            }
            scopedFolders.keys.filter { it.startsWith(BRANCH_PREFIX) &&
                (offline || account != null && scopedId(account, it)?.startsWith("local:") == true) }
                .forEach { session.notifyChildrenChanged(it, Int.MAX_VALUE, null) }
            if (offline) {
                carCatalog.invalidate()
                for (id in listOf(ARTISTS_ID, ALBUMS_ID, SONGS_ID)) session.notifyChildrenChanged(id, Int.MAX_VALUE, null)
                refreshFavoritePages(session)
            }
            historyChanged(session)
        }

        fun historyChanged(session: MediaLibrarySession) {
            session.notifyChildrenChanged(CarHomeTab.Recent.mediaId, Int.MAX_VALUE, null)
            smartListsChanged(session)
        }

        fun queueChanged(session: MediaLibrarySession) {
            val hasItems = player.mediaItemCount > 0
            updatePlaybackButtons(session)
            val index = if (hasItems) player.currentMediaItemIndex else C.INDEX_UNSET
            val version = queueVersion()
            val next = player.nextMediaItemIndex.takeIf {
                it != index && player.repeatMode != Player.REPEAT_MODE_ONE &&
                    queuedItemBelongsToAccount(index) && queuedItemBelongsToAccount(it)
            } ?: C.INDEX_UNSET
            if (version == notifiedQueueVersion && index == notifiedQueueIndex && next == upcomingIndex) return
            val account = app.state().account
            val preview = if (account != null && queuedItemBelongsToAccount(index)) {
                val title = player.getMediaItemAt(index).mediaMetadata.title?.toString()?.takeIf(String::isNotBlank)
                QueuePreview(account, listOfNotNull("${index + 1}/${player.mediaItemCount}", title).joinToString(" · "))
            } else null
            if (preview != queuePreview) {
                queuePreview = preview
                session.notifyChildrenChanged(CarHomeTab.Library.mediaId, Int.MAX_VALUE, null)
            }
            val oldNext = upcomingIndex
            upcomingIndex = next
            app.updateUpcoming(if (next == C.INDEX_UNSET) null else AudiofonyxApplication.Upcoming(
                index, player.getMediaItemAt(index).mediaId, next, player.getMediaItemAt(next).mediaId,
            ))
            val replaced = version != notifiedQueueVersion
            val previous = notifiedQueueIndex
            notifiedQueueVersion = version
            notifiedQueueIndex = index
            val opened = openQueueRanges.toList()
            if (replaced) openQueueRanges.clear()
            for (id in opened) {
                val range = queueRange(id)
                if (range == null) session.notifyChildrenChanged(id, 0, null)
                else if (index in range || previous in range || next in range || oldNext in range) {
                    session.notifyChildrenChanged(id, queueChildCount(range), null)
                }
            }
            session.notifyChildrenChanged(QUEUE_ID, queueChildCount(0 until player.mediaItemCount), null)
            session.notifyChildrenChanged(CarHomeTab.Recent.mediaId, Int.MAX_VALUE, null)
        }

        fun updatePlaybackButtons(session: MediaSession) {
            val buttons = buildList {
                if (isEpisode()) {
                    add(podcastButton(backCommand, CommandButton.ICON_SKIP_BACK_15, uiText(R.string.ui_back_15)))
                    add(podcastButton(forwardCommand, CommandButton.ICON_SKIP_FORWARD_30, uiText(R.string.ui_forward_30)))
                    add(podcastButton(speedCommand, CommandButton.ICON_PLAYBACK_SPEED,
                        uiText(R.string.ui_car_speed_value, player.playbackParameters.speed.speedLabel())))
                    return@buildList
                }
                if (favoriteTarget == currentFavoriteTarget()) {
                    when (isFavorite) {
                        true -> add(removeFavoriteButton)
                        false -> add(addFavoriteButton)
                        null -> Unit
                    }
                }
                if (player.mediaItemCount > 0) {
                    if (player.isCommandAvailable(Player.COMMAND_SET_SHUFFLE_MODE)) {
                        add(if (player.shuffleModeEnabled) shuffleOn else shuffleOff)
                    }
                    if (player.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) {
                        add(when (player.repeatMode) {
                            Player.REPEAT_MODE_ALL -> repeatAll
                            Player.REPEAT_MODE_ONE -> repeatOne
                            else -> repeatOff
                        })
                    }
                    add(removeCurrentButton)
                }
            }
            if (buttons != playbackButtons) {
                playbackButtons = buttons
                session.setMediaButtonPreferences(buttons)
            }
        }

        private fun rootItem(): MediaItem = folder(ROOT_ID, "AudioFonyx")

        private fun <T : Any> libraryRequest(
            params: LibraryParams?,
            block: suspend () -> LibraryResult<T>,
        ): ListenableFuture<LibraryResult<T>> = scope.future {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val cause = app.failureCause(failure)
                if (cause == null) LibraryResult.ofError<T>(SessionError.ERROR_IO, params)
                else LibraryResult.ofError<T>(SessionError(SessionError.ERROR_IO, cause), params ?: LibraryParams.Builder().build())
            }
        }
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            if (isCarController(session, browser)) app.carArtwork.grantTo(browser.packageName)
            return Futures.immediateFuture(LibraryResult.ofItem(rootItem(), params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val queued = queueIndex(mediaId)?.let { queueItem(it, isCarController(session, browser)) }
                ?: queueRange(mediaId)?.let(::queueFolder)
            return libraryRequest(null) {
                if (mediaId.startsWith(DOWNLOAD_ITEM_PREFIX) || mediaId.startsWith("$RESUME_MEDIA_ID:") ||
                    isTrackMediaId(mediaId) || parseCollectionMediaId(mediaId) != null) {
                    app.ensureConnected()
                }
                val account = app.state().account
                val tab = CarHomeTab.entries.firstOrNull { it.mediaId == mediaId }
                val collection = findCollectionTrack(mediaId)?.takeIf { account?.owns(it.track) == true }
                val track = app.findTrack(mediaId)
                    ?.takeIf { account?.owns(it) == true }
                val item = when {
                    mediaId == ROOT_ID -> rootItem()
                    tab != null -> homeTab(tab)
                    mediaId == PODCASTS_ID && account != null && !app.state().offlineOnly -> podcastFolder()
                    mediaId in sections -> sectionFolder(mediaId, uiText(sections.getValue(mediaId)))
                    account != null && mediaId.startsWith(SMART_LIST_PREFIX) ->
                        smartListFromId(account, mediaId)?.let { smartListItem(account, it) }
                    account != null && mediaId.startsWith(SEARCH_RESULT_PREFIX) ->
                        searchCollectionFromId(account, mediaId)?.let { searchItem(account, it) }
                    account != null && mediaId == "$RESUME_MEDIA_ID:${account.accountId}" ->
                        app.savedPlayback(account)?.let { resumeItem(account, it) }
                    collection != null -> collectionMediaItem(collection, mediaId)
                    account != null && mediaId.startsWith(DOWNLOAD_ITEM_PREFIX) ->
                        app.downloadedIndex.load(account).tracks.firstOrNull { downloadId(it) == mediaId }?.let(::downloadItem)
                    track != null -> app.mediaItemFor(track)
                    account != null -> scopedFolders[mediaId]?.takeIf { scopedId(account, mediaId) != null } ?: queued
                    else -> null
                }
                if (item != null && account == app.state().account) LibraryResult.ofItem(item, null)
                else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
            }
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = libraryRequest(params) {
            val window = pageWindow(page, pageSize)
                ?: return@libraryRequest LibraryResult.ofItemList(emptyList(), params)
            app.ensureConnected()
            val connection = app.state()
            val account = connection.account
            if (account == null) {
                return@libraryRequest if (parentId == ROOT_ID) LibraryResult.ofItemList(emptyList(), params)
                else LibraryResult.ofError(SessionError.ERROR_SESSION_SETUP_REQUIRED, params)
            }
            val directoryVersion = app.directoryRevision.value
            val favoriteRequest = parentId == CarHomeTab.Favorites.mediaId || parentId.startsWith(FAVORITES_PAGE_PREFIX)
            val favoriteVersion = app.favoriteRevision.value
            val playlistVersion = app.playlistRevision.value
            val playlistRequest = parentId == PLAYLISTS_ID || parentId.startsWith(PLAYLIST_PREFIX) ||
                parentId.startsWith(PLAYLIST_PAGE_PREFIX)
            val localRequest = connection.offlineOnly || parentId == CarHomeTab.Downloads.mediaId ||
                (favoriteRequest && !app.hasPlaybackNetwork()) ||
                parentId == PODCASTS_ID || parentId.startsWith(SHOW_PREFIX) || parentId.startsWith(LOCAL_SHOW_PREFIX) ||
                parentId.startsWith(BRANCH_PREFIX) && scopedId(account, parentId)?.startsWith("local:") == true
            val storageVersion = app.downloads.storageRevision.value
            val (start, limit) = window
            val rootLimit = browser.connectionHints.getInt(EXTRAS_KEY_ROOT_CHILDREN_LIMIT, DEFAULT_ROOT_LIMIT)
            val tabs = carHomeTabs(rootLimit)
            val items = when (parentId) {
                ROOT_ID -> tabs.page(start, limit).map(::homeTab)
                CarHomeTab.Recent.mediaId -> {
                    val hiddenTabs = CarHomeTab.entries.filterNot { it in tabs }.takeIf { tabs.size == 1 }.orEmpty()
                    val downloaded = if (connection.offlineOnly || !app.hasPlaybackNetwork()) {
                        app.downloadFiles.tracks(account).mapTo(hashSetOf()) { it.id }
                    } else null
                    val recent = recentCarTracks(account, app.localListening.history(account), downloaded)
                    val resume = app.savedPlayback(account)?.let { resumeItem(account, it) }
                    val items = recent.take(RECENT_LIMIT).map { track ->
                        if (track.releaseKind != "podcast") app.mediaItemFor(track)
                        else episodeItem(track, episodeProgress.checkpoint(account, track.id),
                            offline = downloaded != null, saved = downloaded != null)
                    }
                    (listOfNotNull(resume) + hiddenTabs.map(::homeTab) + items)
                        .page(start, limit)
                }
                CarHomeTab.Library.mediaId -> libraryFolders(account, connection.libraries, connection.offlineOnly, tabs).page(start, limit)
                CarHomeTab.Favorites.mediaId -> if (isCarController(session, browser)) {
                    favoriteItems(account, 0u).page(start, limit)
                } else app.favoritePage(account, start, limit).first.map(app::mediaItemFor)
                CarHomeTab.Downloads.mediaId -> downloadedFolders(account).page(start, limit)
                ARTISTS_ID, ALBUMS_ID, SONGS_ID -> {
                    val category = when (parentId) {
                        ARTISTS_ID -> CarCategory.Artists
                        ALBUMS_ID -> CarCategory.Albums
                        else -> CarCategory.Songs
                    }
                    val library = connection.selectedLibraryId ?: connection.libraries.singleOrNull()?.first
                    if (!connection.offlineOnly && category == CarCategory.Songs && library == null) {
                        connection.libraries.map { (id, name) ->
                            branchFolder(account, CarBranch(category, id), name)
                        }.page(start, limit)
                    } else branchChildren(account, CarBranch(category, library), parentId).page(start, limit)
                }
                PODCASTS_ID -> podcastPage(account, null, 0).page(start, limit)
                PLAYLISTS_ID -> if (isCarController(session, browser)) playlistPage(account, null, 0u).page(start, limit)
                    else app.playlists(start, limit).map { scopedFolder(account, PLAYLIST_PREFIX, it.id, it.name) }
                SMART_LISTS_ID -> app.smartLists(account, seed = 0, refreshFavorites = true).entries
                    .filterValues { it.isNotEmpty() }.keys.toList().page(start, limit)
                    .map { smartListItem(account, it) }
                QUEUE_ID -> withContext(Dispatchers.Main.immediate) {
                    queueChildren(0 until player.mediaItemCount, isCarController(session, browser)).page(start, limit)
                }
                else -> if (parentId.startsWith(QUEUE_RANGE_PREFIX)) {
                    withContext(Dispatchers.Main.immediate) {
                        val range = queueRange(parentId) ?: return@withContext emptyList()
                        openQueueRanges.add(parentId)
                        queueChildren(range, isCarController(session, browser)).page(start, limit)
                    }
                } else {
                    val id = scopedId(account, parentId)
                        ?: return@libraryRequest LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, params)
                    when {
                        parentId.startsWith(SHOW_PREFIX) || parentId.startsWith(LOCAL_SHOW_PREFIX) ->
                            podcastPage(account, id.substringBeforeLast(':').ifEmpty { null },
                                id.substringAfterLast(':').toInt(), parentId.startsWith(LOCAL_SHOW_PREFIX)).page(start, limit)
                        parentId.startsWith(ALBUM_PREFIX) ->
                            albumDirectory(account, CarBranch(CarCategory.Album, artist = id), parentId,
                                carCatalog.album(account, id)).page(start, limit)
                        parentId.startsWith(PLAYLIST_PREFIX) -> if (isCarController(session, browser)) {
                            playlistPage(account, id, 0u).page(start, limit)
                        } else {
                            app.downloadCollectionPage(account, id, true, start, limit).tracks.mapIndexed { index, track ->
                                collectionItem(CollectionTrack(track, parentId, start, index))
                            }
                        }
                        parentId.startsWith(FAVORITES_PAGE_PREFIX) -> {
                            val offset = id.toUInt()
                            require(offset > 0u)
                            favoriteItems(account, offset).page(start, limit)
                        }
                        parentId.startsWith(PLAYLIST_PAGE_PREFIX) -> {
                            val offset = id.substringBefore(':').toUInt()
                            require(offset > 0u && ':' in id)
                            playlistPage(account, id.substringAfter(':').ifEmpty { null }, offset).page(start, limit)
                        }
                        parentId.startsWith(ARTIST_PREFIX) || parentId.startsWith(ARTIST_SONGS_PREFIX) -> {
                            val category = if (parentId.startsWith(ARTIST_PREFIX)) CarCategory.Artist else CarCategory.ArtistSongs
                            branchChildren(account, CarBranch(category, connection.selectedLibraryId, id), parentId).page(start, limit)
                        }
                        parentId.startsWith(LIBRARY_PREFIX) -> {
                            require(connection.libraries.any { it.first == id })
                            listOf(CarCategory.Artists, CarCategory.Albums, CarCategory.Songs)
                                .map { branchFolder(account, CarBranch(it, id)) }.page(start, limit)
                        }
                        parentId.startsWith(BRANCH_PREFIX) ->
                            branchChildren(account, CarBranch.decode(id), parentId).page(start, limit)
                        else -> return@libraryRequest LibraryResult.ofError(SessionError.ERROR_BAD_VALUE, params)
                    }
                }
            }
            val current = app.state()
            if (current.account == account && current.offlineOnly == connection.offlineOnly &&
                current.libraryRevision == connection.libraryRevision && current.selectedLibraryId == connection.selectedLibraryId &&
                directoryVersion == app.directoryRevision.value &&
                (!favoriteRequest || favoriteVersion == app.favoriteRevision.value) &&
                (!playlistRequest || playlistVersion == app.playlistRevision.value) &&
                (!localRequest || storageVersion == app.downloads.storageRevision.value)
            ) LibraryResult.ofItemList(items, params)
            else LibraryResult.ofError(SessionError.ERROR_INVALID_STATE, params)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> = reportingFailure(mediaSession, controller) {
            prepareItems(mediaItems)
        }

        /** A failed request to play would otherwise do nothing at all on the screen that asked. */
        private fun <T> reportingFailure(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            block: suspend () -> T,
        ): ListenableFuture<T> = scope.future {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // Only our own messages are shown; the rest of the exceptions speak to developers.
                val known = listOf(
                    R.string.ui_browse_song_download_missing, R.string.ui_voice_music_not_found,
                    R.string.ui_playlist_stale, R.string.ui_download_missing,
                ).map(::uiText)
                val message = failure.message?.takeIf { it in known } ?: app.failureCause(failure)
                    ?: uiText(R.string.ui_browse_track_play_failed)
                session.sendError(controller, SessionError(SessionError.ERROR_IO, message))
                app.checkCredential()
                throw failure
            }
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val singleId = mediaItems.singleOrNull()?.mediaId
            if (singleId?.startsWith(QUEUE_ITEM_PREFIX) == true) {
                val index = queueIndex(singleId)
                    ?: return Futures.immediateFailedFuture(IllegalArgumentException(uiText(R.string.ui_queue_changed)))
                val queue = List(player.mediaItemCount, player::getMediaItemAt)
                return Futures.immediateFuture(MediaItemsWithStartPosition(queue, index, C.TIME_UNSET))
            }
            return reportingFailure(mediaSession, controller) {
                val request = mediaItems.singleOrNull()?.requestMetadata
                val query = request?.searchQuery
                if (query != null) {
                    return@reportingFailure playVoice(VoiceQuery.parse(query, request.extras))
                }
                if (singleId == RESUME_MEDIA_ID || singleId?.startsWith("$RESUME_MEDIA_ID:") == true) {
                    return@reportingFailure restorePlayback(singleId)
                }
                if (singleId?.startsWith(DOWNLOAD_ITEM_PREFIX) == true) {
                    app.ensureConnected()
                    val account = checkNotNull(app.state().account)
                    val library = app.downloadedIndex.load(account)
                    val selectedTrack = library.tracks.firstOrNull { downloadId(it) == singleId }
                        ?: error(uiText(R.string.ui_download_missing))
                    if (selectedTrack.releaseKind == "podcast") {
                        val resume = episodeProgress.resume(account, selectedTrack.id)
                        return@reportingFailure MediaItemsWithStartPosition(
                            prepareTracks(listOf(selectedTrack), downloadedOnly = true), 0, resume)
                    }
                    val downloads = library.music
                    val selected = downloads.indexOfFirst { downloadId(it) == singleId }
                    require(selected >= 0)
                    val first = minOf(selected, (downloads.size - DOWNLOAD_QUEUE_LIMIT).coerceAtLeast(0))
                    val queue = downloads.drop(first).take(DOWNLOAD_QUEUE_LIMIT)
                    return@reportingFailure MediaItemsWithStartPosition(prepareTracks(queue, downloadedOnly = true), selected - first, C.TIME_UNSET)
                }
                if (singleId?.startsWith(SMART_LIST_PREFIX) == true) {
                    val account = checkNotNull(app.state().account)
                    val list = requireNotNull(smartListFromId(account, singleId))
                    val snapshot = app.smartLists(account, kotlin.random.Random.nextInt(), refreshFavorites = true)
                    val tracks = snapshot.entries[list].orEmpty()
                    require(tracks.isNotEmpty() && app.state().account == account)
                    return@reportingFailure MediaItemsWithStartPosition(prepareTracks(tracks), 0, C.TIME_UNSET)
                }
                if (singleId?.startsWith(SEARCH_RESULT_PREFIX) == true) {
                    val account = checkNotNull(app.state().account)
                    val match = requireNotNull(searchCollectionFromId(account, singleId))
                    return@reportingFailure playVoiceTracks(account, voiceSearch.tracks(account, match))
                }
                val episode = singleId?.let { app.findTrack(it) }?.takeIf { it.releaseKind == "podcast" }
                if (episode != null) {
                    val account = checkNotNull(app.state().account)
                    require(account.owns(episode))
                    val resume = episodeProgress.resume(account, episode.id, startPositionMs.coerceAtLeast(0))
                    return@reportingFailure MediaItemsWithStartPosition(prepareItems(mediaItems), 0, resume)
                }
                val collection = singleId?.let { findCollectionTrack(it) }
                if (collection != null) return@reportingFailure playCollection(collection, startPositionMs)
                val resolvedItems = prepareItems(mediaItems)
                val resolvedStart = if (resolvedItems.isEmpty()) C.INDEX_UNSET
                else startIndex.takeIf { it in resolvedItems.indices } ?: 0
                MediaItemsWithStartPosition(resolvedItems, resolvedStart, startPositionMs)
            }
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaItemsWithStartPosition> = scope.future {
            if (isForPlayback) {
                restorePlayback(allowDownloadFallback = true)
            } else {
                val account = app.lastSavedAccount()
                val saved = account?.let { app.savedPlayback(it) }
                if (saved == null) MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                else MediaItemsWithStartPosition(listOf(resumeItem(account, saved)), 0, saved.positionMs)
            }
        }

        private fun resumeItem(account: SavedAudioAccount, saved: SavedPlayback): MediaItem = MediaItem.Builder()
            .setMediaId("$RESUME_MEDIA_ID:${account.accountId}")
            .setMediaMetadata(app.mediaItemFor(saved.currentTrack).mediaMetadata.buildUpon()
                .setTitle(uiText(R.string.ui_car_continue_named, saved.currentTrack.title))
                .setDisplayTitle(uiText(R.string.ui_car_continue_named, saved.currentTrack.title))
                .setArtist(saved.currentTrack.artist)
                .setSubtitle(listOfNotNull(saved.currentTrack.artist?.takeIf(String::isNotBlank), saved.detail()).joinToString(" · "))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build())
            .build()

        // Android Auto can retain IDs across process death, when the in-memory track map is empty.
        private fun downloadId(track: FfiTrack) = DOWNLOAD_ITEM_PREFIX + app.stableMediaId(track)

        private suspend fun downloadedFolders(account: SavedAudioAccount): List<MediaItem> {
            val library = app.downloadedIndex.load(account)
            if (library.tracks.isEmpty()) return emptyList()
            return buildList<MediaItem> {
                fun addSection(category: CarCategory, count: Int) {
                    if (count > 0) add(branchFolder(account, CarBranch(category, downloads = true),
                        subtitle = uiText(R.string.car_local_count, count)))
                }
                addSection(CarCategory.Artists, library.artists.size)
                addSection(CarCategory.Albums, library.albums.size)
                addSection(CarCategory.Songs, library.music.size)
                if (library.podcasts.isNotEmpty()) {
                    val root = scopedFolder(account, LOCAL_SHOW_PREFIX, ":0", uiText(R.string.ui_saved_podcasts))
                    val item = podcastFolder(root, uiText(R.string.car_local_count, library.podcasts.size))
                    scopedFolders[item.mediaId] = item
                    add(item)
                }
                for (track in library.music.take(8)) {
                    add(grouped(downloadItem(track), uiText(R.string.car_songs)))
                }
            }
        }

        private fun downloadItem(track: FfiTrack): MediaItem {
            val item = app.playableItem(track, cacheOnly = true)
            return item.buildUpon().setMediaId("$DOWNLOAD_ITEM_PREFIX${item.mediaId}").build()
        }

        private suspend fun restorePlayback(
            mediaId: String = RESUME_MEDIA_ID,
            allowDownloadFallback: Boolean = false,
        ): MediaItemsWithStartPosition {
            app.ensureConnected()
            val account = checkNotNull(app.state().account)
            check(mediaId == RESUME_MEDIA_ID || mediaId == "$RESUME_MEDIA_ID:${account.accountId}")
            val localOnly = app.state().offlineOnly || !app.hasPlaybackNetwork()
            val saved = app.savedPlayback(account, downloadedOnly = localOnly)
            if (saved == null) {
                if (localOnly && allowDownloadFallback && app.playbackResume.load(account) == null) {
                    val library = app.downloadedIndex.load(account)
                    val downloads = library.music.take(DOWNLOAD_QUEUE_LIMIT)
                    if (downloads.isNotEmpty()) {
                        return MediaItemsWithStartPosition(prepareTracks(downloads, downloadedOnly = true), 0, C.TIME_UNSET)
                    }
                    val recent = recentCarTracks(account, app.localListening.history(account), library.trackIds)
                    val episode = (recent.asSequence() + library.tracks.asSequence())
                        .firstOrNull { episodeProgress.resume(account, it.id) > 0 }
                    if (episode != null) {
                        val position = episodeProgress.resume(account, episode.id)
                        return MediaItemsWithStartPosition(prepareTracks(listOf(episode), downloadedOnly = true), 0, position)
                    }
                }
                if (allowDownloadFallback) return MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET)
                error(uiText(R.string.ui_resume_unavailable))
            }
            val (resuming, prepared) = try {
                saved to prepareTracks(saved.tracks, downloadedOnly = localOnly)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (localOnly) throw failure
                val local = app.savedPlayback(account, downloadedOnly = true) ?: throw failure
                local to prepareTracks(local.tracks, downloadedOnly = true)
            }
            try {
                withContext(Dispatchers.Main.immediate) {
                    check(app.state().account == account)
                    player.repeatMode = resuming.repeatMode
                    player.shuffleModeEnabled = resuming.shuffle
                }
                val origin = resuming.origin
                val items = if (origin == null) prepared else prepared.mapIndexed { index, item ->
                    item.buildUpon().setTag(OfflineSlot(origin, index)).build()
                }
                val start = if (resuming.currentTrack.releaseKind == "podcast")
                    episodeProgress.resume(account, resuming.currentTrack.id, resuming.positionMs) else resuming.positionMs
                check(app.state().account == account)
                return MediaItemsWithStartPosition(items, resuming.index, start)
            } catch (failure: Exception) {
                release(prepared)
                throw failure
            }
        }

        private fun smartListItem(account: SavedAudioAccount, list: SmartList): MediaItem = MediaItem.Builder()
            .setMediaId("$SMART_LIST_PREFIX${account.accountId}:${list.id}")
            .setMediaMetadata(MediaMetadata.Builder()
                .setTitle(list.title)
                .setArtworkUri(resourceIcon(R.drawable.ic_shuffle))
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .build())
            .build()

        private fun smartListFromId(account: SavedAudioAccount, mediaId: String): SmartList? {
            val prefix = "$SMART_LIST_PREFIX${account.accountId}:"
            if (!mediaId.startsWith(prefix)) return null
            return SmartList.entries.firstOrNull { it.id == mediaId.removePrefix(prefix) }
        }


        private fun podcastFolder(
            item: MediaItem = folder(PODCASTS_ID, uiText(R.string.ui_podcasts)), subtitle: String? = null,
        ): MediaItem {
            val style = Bundle().apply {
                putInt(EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
                putInt(EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            }
            return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_PODCASTS)
                .setArtworkUri(resourceIcon(R.drawable.ic_podcast)).setSubtitle(subtitle).setExtras(style).build()).build()
        }

        private fun episodeItem(
            track: FfiTrack, checkpoint: Long, offline: Boolean, saved: Boolean, date: String? = null,
        ): MediaItem {
            val item = if (offline) downloadItem(track) else app.mediaItemFor(track)
            val position = checkpoint.coerceAtLeast(0)
            val duration = track.durationSeconds?.times(1000)?.toLong()?.takeIf { ms -> ms > 0 }
            val status = when {
                checkpoint < 0 -> uiText(R.string.ui_played)
                position > 0 -> episodeProgressLabel(position, duration)
                else -> date?.take(10) ?: track.artist
            }
            val subtitle = listOfNotNull(status, duration?.takeIf { position == 0L }?.let(::playbackTime)).joinToString(" · ")
            val extras = item.mediaMetadata.extras?.let { b -> Bundle(b) } ?: Bundle()
            if (offline || saved) extras.putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS,
                MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED)
            extras.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, when {
                checkpoint < 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
                position > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
                else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
            })
            if (duration != null && position > 0) extras.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE,
                (position.toDouble() / duration).coerceIn(0.0, 1.0))
            return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setSubtitle(subtitle).setExtras(extras).build()).build()
        }

        private suspend fun podcastPage(
            account: SavedAudioAccount, show: String?, offset: Int, localOnly: Boolean = false,
        ): List<MediaItem> {
            val offline = localOnly || app.state().offlineOnly
            val prefix = if (localOnly) LOCAL_SHOW_PREFIX else SHOW_PREFIX
            val local = app.downloadedIndex.load(account)
            val size = CAR_FOLDER_SIZE - 1
            val rows = if (show == null) {
                val shows = if (offline) local.podcasts.map { (id, tracks) ->
                    Triple(id, tracks.first().podcastTitle ?: tracks.first().album ?: tracks.first().artist ?: id, tracks.first().artist)
                } else app.nativePodcasts(account).map { Triple(it.id, it.title, it.author) }
                shows.drop(offset).take(size + 1).map { (id, title, author) ->
                    val folder = scopedFolder(account, prefix, "$id:0", title)
                    val subtitle = author?.takeIf { it.isNotBlank() && it != title }
                    folder.buildUpon().setMediaMetadata(folder.mediaMetadata.buildUpon()
                        .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST)
                        .setArtworkUri(resourceIcon(R.drawable.ic_podcast))
                        .setSubtitle(subtitle).build()).build().also { row -> scopedFolders[row.mediaId] = row }
                }
            } else {
                val episodes = if (offline) local.podcasts[show].orEmpty().map { it to null }
                    else app.nativePodcastEpisodes(account, show).map { it.track to it.publishedAt }
                episodes.drop(offset).take(size + 1).map { (track, date) ->
                    episodeItem(track, episodeProgress.checkpoint(account, track.id),
                        offline, track.id in local.trackIds, date)
                }
            }
            if (rows.size <= size) return rows
            val next = "${show?.toString().orEmpty()}:${offset + size}"
            return rows.take(size) + scopedFolder(account, prefix, next, uiText(R.string.ui_more))
        }

        // A head unit may only request the first page. Reserve one row for continuation.
        private suspend fun favoriteItems(account: SavedAudioAccount, offset: UInt): List<MediaItem> =
            songPage(offset, { start, limit -> app.favoritePage(account, start, limit) }) { next ->
                scopedFolder(account, FAVORITES_PAGE_PREFIX, next.toString(), uiText(R.string.ui_more_favorites))
            }

        private suspend fun songPage(
            offset: UInt,
            load: suspend (UInt, UInt) -> Pair<List<FfiTrack>, UInt?>,
            more: (UInt) -> MediaItem,
        ): List<MediaItem> {
            val (tracks, next) = load(offset, (CAR_FOLDER_SIZE - 1).toUInt())
            return buildList {
                tracks.mapTo(this, app::mediaItemFor)
                if (next != null) {
                    check(next > offset)
                    add(more(next))
                }
            }
        }

        private suspend fun playlistPage(account: SavedAudioAccount, id: String?, offset: UInt): List<MediaItem> {
            check(app.state().account == account && !app.state().offlineOnly)
            val size = CAR_FOLDER_SIZE - 1
            val items = mutableListOf<MediaItem>()
            val next = if (id == null) {
                val rows = app.playlists(offset, CAR_FOLDER_SIZE.toUInt())
                rows.take(size).mapTo(items) { scopedFolder(account, PLAYLIST_PREFIX, it.id, it.name) }
                if (rows.size > size) offset + size.toUInt() else null
            } else {
                val parent = "$PLAYLIST_PREFIX${account.accountId}:${encodeLibraryId(id)}"
                val page = app.downloadCollectionPage(account, id, true, offset, size.toUInt())
                page.tracks.mapIndexedTo(items) { index, track ->
                    check(account.owns(track))
                    collectionItem(CollectionTrack(track, parent, offset, index))
                }
                page.next
            }
            if (next != null) {
                check(next > offset)
                val label = if (id == null) uiText(R.string.ui_more_playlists) else uiText(R.string.ui_more_songs)
                items += scopedFolder(account, PLAYLIST_PAGE_PREFIX, "$next:${id.orEmpty()}",
                    uiText(R.string.ui_car_section_from, label, next.toLong() + 1))
            }
            return items
        }

        private fun collectionItem(entry: CollectionTrack): MediaItem {
            val item = app.playableItem(entry.track, entry.downloaded)
            val id = "${entry.parent}:${entry.start}:${entry.position}:${item.mediaId}"
            collectionTracks[id] = entry
            return collectionMediaItem(entry, id, item)
        }

        private fun collectionMediaItem(
            entry: CollectionTrack, id: String, item: MediaItem = app.playableItem(entry.track, entry.downloaded),
        ): MediaItem {
            val builder = item.buildUpon().setMediaId(id)
            val number = when {
                entry.album -> entry.track.albumPosition()
                entry.parent.startsWith(PLAYLIST_PREFIX) -> (entry.start.toLong() + entry.position + 1).toString()
                else -> null
            }
            number?.let { position ->
                val detail = listOfNotNull(position, entry.track.artist).joinToString(" · ")
                builder.setMediaMetadata(item.mediaMetadata.buildUpon().setSubtitle(detail).build())
            }
            return builder.build()
        }

        private fun branchFolder(
            account: SavedAudioAccount, branch: CarBranch, name: String = branch.category.title,
            subtitle: String? = null,
        ): MediaItem {
            val item = scopedFolder(account, BRANCH_PREFIX, branch.encode(), name)
            val art = when (branch.category) {
                CarCategory.Artist, CarCategory.LocalArtist ->
                    app.carArtwork.uri(account, CarArtKind.Artist, requireNotNull(branch.artist), name,
                        cacheOnly = branch.category == CarCategory.LocalArtist)
                CarCategory.Album, CarCategory.LocalAlbum -> app.carArtwork.uri(account, CarArtKind.Album,
                    requireNotNull(branch.artist), cacheOnly = branch.category == CarCategory.LocalAlbum)
                else -> resourceIcon(when (branch.category) {
                    CarCategory.Artists -> R.drawable.ic_car_artist
                    CarCategory.Albums, CarCategory.ArtistAlbums -> R.drawable.ic_car_album
                    else -> R.drawable.ic_car_music
                })
            }
            val artist = branch.category == CarCategory.Artist || branch.category == CarCategory.LocalArtist
            val artistRange = branch.category == CarCategory.Artists && branch.end != Int.MAX_VALUE
            val result = item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .apply {
                    if (artist) setMediaType(MediaMetadata.MEDIA_TYPE_ARTIST).setArtist(name)
                    if (branch.category == CarCategory.Artists) setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS)
                }
                .setArtworkUri(art).setSubtitle(subtitle)
                .setExtras(Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply {
                    // A folder's browsable style describes its children, not the folder itself.
                    if (artist || artistRange) {
                        putInt(EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, if (artist) EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                            else EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                    }
                    putInt(EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, when (branch.category) {
                        CarCategory.Artists, CarCategory.Albums, CarCategory.ArtistAlbums ->
                            EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
                        else -> EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
                    })
                    putInt(EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                }).build()).build()
            scopedFolders[result.mediaId] = result
            return result
        }

        private fun directory(
            account: SavedAudioAccount, branch: CarBranch, entries: List<FfiMusicEntry>,
            downloaded: DownloadedLibrary? = null,
        ): List<MediaItem> {
            val end = minOf(branch.end, entries.size)
            if (branch.first >= end) return emptyList()
            val artists = branch.category == CarCategory.Artists
            val groups = carRanges(branch.first, end, if (artists) CAR_ARTIST_FOLDER_SIZE else CAR_FOLDER_SIZE)
            if (groups.isNotEmpty()) return groups.map { range ->
                val from = rangeLabel(entries[range.first].name)
                val to = rangeLabel(entries[range.last].name)
                val positions = "${range.first + 1}–${range.last + 1}"
                val title = if (from == to) "$from · $positions" else "$from – $to"
                val unit = if (artists) uiText(R.string.ui_artist_unit) else uiText(R.string.ui_album_unit)
                val rangeBranch = branch.copy(first = range.first, end = range.last + 1,
                    library = if (downloaded != null) null else branch.library, downloads = downloaded != null)
                branchFolder(account, rangeBranch, title, uiText(R.string.ui_car_range_subtitle, range.count(), unit, positions))
            }
            return entries.subList(branch.first, end).map { entry ->
                val local = downloaded != null
                val category = when {
                    local && artists -> CarCategory.LocalArtist
                    local -> CarCategory.LocalAlbum
                    artists -> CarCategory.Artist
                    else -> return@map scopedFolder(account, ALBUM_PREFIX, entry.id, entry.name)
                }
                val child = CarBranch(category, if (local) null else branch.library, entry.id, downloads = local)
                branchFolder(account, child, entry.name, downloaded?.groupDetail(category == CarCategory.LocalArtist, entry.id))
            }
        }

        private suspend fun branchChildren(
            account: SavedAudioAccount, branch: CarBranch, parent: String,
        ): List<MediaItem> {
            val state = app.state()
            require(state.account == account)
            require(branch.library == null || state.libraries.any { it.first == branch.library })
            if (branch.category == CarCategory.Album) {
                return albumDirectory(account, branch, parent, carCatalog.album(account, requireNotNull(branch.artist)))
            }
            if (state.offlineOnly || branch.downloads) {
                val local = app.downloadedIndex.load(account)
                return when (branch.category) {
                    CarCategory.Artists -> directory(account, branch, local.artists, local)
                    CarCategory.Albums -> directory(account, branch, local.albums, local)
                    CarCategory.ArtistAlbums -> directory(account, branch, local.artistAlbums(requireNotNull(branch.artist)), local)
                    CarCategory.LocalAlbum -> albumDirectory(account, branch.copy(downloads = true, library = null),
                        parent, local.albumSongs(requireNotNull(branch.artist)))
                    CarCategory.LocalArtist -> {
                        val artist = requireNotNull(branch.artist)
                        val albums = local.artistAlbums(artist)
                        val tracks = local.artistSongs(artist)
                        if (albums.isEmpty() || branch.first != 0 || branch.end != Int.MAX_VALUE) {
                            songDirectory(account, branch, parent, tracks)
                        } else {
                            val root = branch.copy(library = null, downloads = true)
                            listOf(
                                branchFolder(account, root.copy(category = CarCategory.ArtistSongs),
                                    subtitle = org.audiofonyx.app.songCount(tracks.size)),
                                branchFolder(account, root.copy(category = CarCategory.ArtistAlbums),
                                    subtitle = albumCount(albums.size)),
                            )
                        }
                    }
                    else -> songDirectory(account, branch, parent, local.songs(branch))
                }
            }
            require(branch.category != CarCategory.LocalAlbum && branch.category != CarCategory.LocalArtist)
            when (branch.category) {
                CarCategory.Artists, CarCategory.Albums ->
                    return directory(account, branch, carCatalog.entries(account, branch))
                CarCategory.Songs -> {
                    val id = requireNotNull(branch.library)
                    return songPage(branch.first.toUInt(), { start, limit ->
                        app.browseLibraryTracks(account, id, start, limit)
                    }) { next ->
                        check(next < Int.MAX_VALUE.toUInt())
                        branchFolder(account, branch.copy(first = next.toInt()), uiText(R.string.ui_more_songs))
                    }
                }
                else -> Unit
            }
            val tracks = app.discography(account, branch.library, requireNotNull(branch.artist)).first
            val albums = app.carArtistAlbums(tracks)
            if (branch.category == CarCategory.ArtistAlbums) return directory(account, branch, albums)
            if (branch.category == CarCategory.ArtistSongs) return songDirectory(account, branch, parent, tracks)
            return buildList {
                if (tracks.isNotEmpty()) {
                    add(branchFolder(account, branch.copy(category = CarCategory.ArtistSongs),
                        subtitle = org.audiofonyx.app.songCount(tracks.size)))
                }
                if (albums.size > ARTIST_ALBUM_PREVIEW_SIZE) {
                    add(branchFolder(account, branch.copy(category = CarCategory.ArtistAlbums), subtitle = albumCount(albums.size)))
                }
                albums.take(ARTIST_ALBUM_PREVIEW_SIZE).forEach {
                    add(grouped(scopedFolder(account, ALBUM_PREFIX, it.id, it.name), uiText(R.string.car_albums)))
                }
                tracks.take(ARTIST_SONG_PREVIEW_SIZE).forEachIndexed { index, track ->
                    add(grouped(collectionItem(CollectionTrack(track, parent, 0u, index)), uiText(R.string.car_songs)))
                }
            }
        }

        private fun albumDirectory(
            account: SavedAudioAccount, branch: CarBranch, parent: String, songs: List<FfiTrack>,
        ): List<MediaItem> {
            val discs = albumDiscs(songs)
            val number = branch.disc
            if (number != null) {
                val disc = discs.firstOrNull { it.number == number } ?: return emptyList()
                return songDirectory(account, branch, parent, songs.subList(disc.first, disc.end), disc.first)
            }
            if (branch.first == 0 && branch.end == Int.MAX_VALUE && discs.size in 2..CAR_FOLDER_SIZE) {
                return discs.map { disc ->
                    branchFolder(account, branch.copy(disc = disc.number),
                        uiText(R.string.ui_disc_number, disc.number), disc.detail())
                }
            }
            return songDirectory(account, branch, parent, songs)
        }

        private fun songDirectory(
            account: SavedAudioAccount, branch: CarBranch, parent: String, tracks: List<FfiTrack>,
            albumOffset: Int = 0,
        ): List<MediaItem> {
            val end = minOf(branch.end, tracks.size)
            if (branch.first >= end) return emptyList()
            val ranges = carRanges(branch.first, end)
            if (ranges.isNotEmpty()) return ranges.map { range ->
                branchFolder(account, branch.copy(first = range.first, end = range.last + 1),
                    uiText(R.string.ui_car_track_range, range.first + 1, range.last + 1),
                    if (branch.isAlbum) {
                        val first = tracks[range.first].albumDisc
                        val last = tracks[range.last].albumDisc
                        if (first == last) uiText(R.string.ui_disc_number, first) else uiText(R.string.ui_car_disc_range, first, last)
                    } else null)
            }
            return (branch.first until end).map { i ->
                if (branch.downloads && branch.category == CarCategory.Songs) downloadItem(tracks[i])
                else {
                    val track = tracks[i]
                    collectionItem(CollectionTrack(track, parent, 0u, albumOffset + i,
                        downloaded = branch.downloads || app.state().offlineOnly, album = branch.isAlbum))
                }
            }
        }

        private suspend fun playCollection(entry: CollectionTrack, startPositionMs: Long): MediaItemsWithStartPosition {
            val account = checkNotNull(app.state().account)
            require(account.owns(entry.track))
            val id = requireNotNull(scopedId(account, entry.parent))
            val legacyArtist = entry.parent.startsWith(ARTIST_PREFIX) || entry.parent.startsWith(ARTIST_SONGS_PREFIX)
            if (entry.parent.startsWith(BRANCH_PREFIX) || legacyArtist || entry.parent.startsWith(ALBUM_PREFIX)) {
                val branch = when {
                    legacyArtist -> CarBranch(CarCategory.ArtistSongs, app.state().selectedLibraryId, id)
                    entry.parent.startsWith(ALBUM_PREFIX) -> CarBranch(CarCategory.Album, artist = id)
                    else -> CarBranch.decode(id)
                }
                val offline = app.state().offlineOnly
                val local = offline || branch.downloads || entry.downloaded
                val tracks = when {
                    branch.category == CarCategory.Album -> carCatalog.album(account, requireNotNull(branch.artist))
                    local -> app.downloadedIndex.load(account).songs(branch)
                    else -> app.discography(account, branch.library, requireNotNull(branch.artist)).first
                }
                val index = entry.position.takeIf { tracks.getOrNull(it)?.id == entry.track.id }
                    ?: tracks.indexOfFirst { it.id == entry.track.id }
                require(index >= 0 && app.state().account == account && offline == app.state().offlineOnly)
                // Disc folders are navigation only. Keep the whole album and its absolute position.
                if (branch.isAlbum) {
                    return MediaItemsWithStartPosition(prepareTracks(tracks, downloadedOnly = local), index, startPositionMs)
                }
                val first = minOf(index, (tracks.size - DOWNLOAD_QUEUE_LIMIT).coerceAtLeast(0))
                val queue = tracks.drop(first).take(DOWNLOAD_QUEUE_LIMIT)
                return MediaItemsWithStartPosition(prepareTracks(queue, downloadedOnly = local), index - first, startPositionMs)
            }
            require(entry.parent.startsWith(PLAYLIST_PREFIX))
            val revision = app.playlistRevision.value
            val tracks = mutableListOf<FfiTrack>()
            var offset: UInt? = 0u
            var selected: Int? = null
            while (offset != null) {
                val pageLimit = if (offset < entry.start) minOf(100u, entry.start - offset) else 100u
                val page = app.downloadCollectionPage(account, id, true, offset, pageLimit)
                check(app.playlistRevision.value == revision)
                if (offset == entry.start) selected = tracks.size + entry.position
                tracks += page.tracks
                val next = page.next
                check(next == null || next > offset)
                offset = next
            }
            val index = requireNotNull(selected)
            check(tracks.getOrNull(index)?.id == entry.track.id && app.state().account == account) {
                uiText(R.string.ui_playlist_stale)
            }
            val prepared = prepareTracks(tracks)
            if (app.playlistRevision.value != revision) {
                release(prepared)
                error(uiText(R.string.ui_playlist_stale))
            }
            return MediaItemsWithStartPosition(prepared, index, startPositionMs)
        }

        private suspend fun prepareItems(mediaItems: List<MediaItem>): List<MediaItem> {
            app.ensureConnected()
            val account = checkNotNull(app.state().account)
            val downloads by lazy { app.downloadFiles.tracks(account).associateBy(::downloadId) }
            val tracks = mediaItems.flatMap { requested ->
                val query = requested.requestMetadata.searchQuery
                val collection = searchCollectionFromId(account, requested.mediaId)
                when {
                    query != null -> voiceSearch.resolve(account, VoiceQuery.parse(query, requested.requestMetadata.extras))
                    collection != null -> voiceSearch.tracks(account, collection)
                    requested.mediaId.startsWith(DOWNLOAD_ITEM_PREFIX) -> listOfNotNull(downloads[requested.mediaId])
                    else -> listOfNotNull(
                        app.findTrack(requested.mediaId)
                            ?: findCollectionTrack(requested.mediaId)?.track,
                    )
                }.also { require(it.isNotEmpty()) { uiText(R.string.ui_voice_music_not_found) } }
            }
            return prepareTracks(tracks, downloadedOnly = mediaItems.any {
                it.mediaId.startsWith(DOWNLOAD_ITEM_PREFIX) || collectionTracks[it.mediaId]?.downloaded == true
            })
        }

        private suspend fun playVoice(query: VoiceQuery): MediaItemsWithStartPosition {
            app.ensureConnected()
            val account = checkNotNull(app.state().account)
            if (query.term.isNotBlank() || query.kind != null) {
                return playVoiceTracks(account, voiceSearch.resolve(account, query))
            }
            val current = withContext(Dispatchers.Main.immediate) {
                val track = player.currentMediaItem?.mediaId?.let(app::trackForMediaId)
                if (track == null || !account.owns(track) || app.state().account != account) null
                else MediaItemsWithStartPosition(
                    List(player.mediaItemCount, player::getMediaItemAt),
                    player.currentMediaItemIndex,
                    player.currentPosition,
                )
            }
            if (current != null) return current
            val saved = app.savedPlayback(account)
            val offline = app.state().offlineOnly || !app.hasPlaybackNetwork()
            if (saved != null) return restorePlayback("$RESUME_MEDIA_ID:${account.accountId}")
            val tracks = if (offline) app.downloadFiles.tracks(account).take(100)
                else app.state().libraries.firstOrNull()?.let { (id, _) -> app.loadTracks(id, 0u, 100u) }.orEmpty()
            return playVoiceTracks(account, tracks)
        }

        private suspend fun playVoiceTracks(account: SavedAudioAccount, tracks: List<FfiTrack>): MediaItemsWithStartPosition {
            require(tracks.isNotEmpty()) { uiText(R.string.ui_voice_music_not_found) }
            check(app.state().account == account && tracks.all(account::owns))
            return MediaItemsWithStartPosition(prepareTracks(tracks), 0, C.TIME_UNSET)
        }

        private suspend fun prepareTracks(tracks: List<FfiTrack>, downloadedOnly: Boolean = false, forceOriginal: Boolean = false): List<MediaItem> {
            val account = checkNotNull(app.state().account)
            // Keep at most four workers even for a long box set. Each slot has a single writer.
            val prepared = arrayOfNulls<MediaItem>(tracks.size)
            val cursor = java.util.concurrent.atomic.AtomicInteger()
            try {
                coroutineScope {
                    repeat(minOf(4, tracks.size)) {
                        launch {
                            while (true) {
                                val index = cursor.getAndIncrement()
                                val track = tracks.getOrNull(index) ?: break
                                check(app.state().account == account && account.owns(track))
                                prepared[index] = app.prepareTrack(track, downloadedOnly, forceOriginal)
                            }
                        }
                    }
                }
                check(app.state().account == account)
                return prepared.requireNoNulls().asList()
            } catch (failure: Exception) {
                release(prepared.filterNotNull())
                throw failure
            }
        }

        private fun release(items: Iterable<MediaItem>) {
            items.forEach { item ->
                item.localConfiguration?.uri?.takeIf { it.scheme == AudiofonyxStreamDataSource.STREAM_SCHEME }
                    ?.host?.let(app::releasePreparedStream)
            }
        }

        private fun searchItem(account: SavedAudioAccount, match: MusicMatch): MediaItem {
            match.track?.let { return app.mediaItemFor(it) }
            match.smartList?.let { return smartListItem(account, it) }
            return MediaItem.Builder()
                .setMediaId("$SEARCH_RESULT_PREFIX${account.accountId}:${match.kind.name}:${encodeLibraryId(match.id)}:${encodeLibraryId(match.title)}")
                .setMediaMetadata(MediaMetadata.Builder()
                    .setTitle(match.title)
                    .setArtworkUri(match.kind.collection?.let { kind -> app.carArtwork.uri(account, kind.artKind(), match.id, match.title) })
                    .setSubtitle(when (match.kind) {
                        VoiceKind.Artist -> uiText(R.string.ui_artist)
                        VoiceKind.Album -> uiText(R.string.ui_album)
                        VoiceKind.Playlist -> uiText(R.string.ui_playlist)
                        VoiceKind.Song -> null
                    })
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build())
                .build()
        }

        private fun searchCollectionFromId(account: SavedAudioAccount, mediaId: String): MusicMatch? {
            val prefix = "$SEARCH_RESULT_PREFIX${account.accountId}:"
            if (!mediaId.startsWith(prefix)) return null
            val parts = mediaId.removePrefix(prefix).split(':', limit = 3)
            if (parts.size != 3) return null
            val kind = VoiceKind.entries.firstOrNull { it.collection != null && it.name == parts[0] } ?: return null
            val id = decodeLibraryId(parts[1])?.takeIf(String::isNotBlank) ?: return null
            val title = decodeLibraryId(parts[2])?.takeIf(String::isNotBlank) ?: return null
            return MusicMatch(kind, id, title)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> = libraryRequest(params) {
            app.ensureConnected()
            val account = app.state().account
                ?: return@libraryRequest LibraryResult.ofError(SessionError.ERROR_SESSION_SETUP_REQUIRED, params)
            val count = voiceSearch.find(account, VoiceQuery.parse(query, params?.extras)).size
            withContext(Dispatchers.Main.immediate) {
                if (app.state().account != account) {
                    LibraryResult.ofError(SessionError.ERROR_INVALID_STATE, params)
                } else {
                    session.notifySearchResultChanged(browser, query, count, params)
                    LibraryResult.ofVoid(params)
                }
            }
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = libraryRequest(params) {
            val (start, limit) = pageWindow(page, pageSize)
                ?: return@libraryRequest LibraryResult.ofItemList(emptyList(), params)
            app.ensureConnected()
            val account = app.state().account
                ?: return@libraryRequest LibraryResult.ofError(SessionError.ERROR_SESSION_SETUP_REQUIRED, params)
            val matches = voiceSearch.find(account, VoiceQuery.parse(query, params?.extras))
            if (app.state().account != account) LibraryResult.ofError(SessionError.ERROR_INVALID_STATE, params)
            else LibraryResult.ofItemList(matches.page(start, limit).map { searchItem(account, it) }, params)
        }

        private fun <T> List<T>.page(start: UInt, limit: UInt): List<T> =
            drop(start.toLong().coerceAtMost(size.toLong()).toInt()).take(limit.toInt())

        private fun pageWindow(page: Int, pageSize: Int): Pair<UInt, UInt>? {
            if (page < 0 || pageSize <= 0) return null
            val limit = pageSize.coerceAtMost(MAX_PAGE_SIZE).toUInt()
            val start = page.toULong() * pageSize.toULong()
            return if (start <= UInt.MAX_VALUE.toULong()) start.toUInt() to limit else null
        }

        private fun folder(id: String, name: String): MediaItem = MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(name).setIsBrowsable(true).setIsPlayable(false).build())
            .build()

        private fun resourceIcon(icon: Int): Uri = Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(app.packageName).appendPath(icon.toString()).build()

        private fun homeTab(tab: CarHomeTab): MediaItem {
            val item = folder(tab.mediaId, uiText(tab.label))
            val icon = resourceIcon(tab.icon)
            return item.buildUpon()
                .setMediaMetadata(item.mediaMetadata.buildUpon().setArtworkUri(icon).build())
                .build()
        }

        private fun libraryFolders(
            account: SavedAudioAccount,
            libraries: List<Pair<String, String>>,
            offline: Boolean,
            tabs: List<CarHomeTab>,
        ): List<MediaItem> =
            CarHomeTab.entries.filter { tabs.size > 1 && it !in tabs }.map(::homeTab) +
                listOfNotNull(podcastFolder().takeUnless { offline }) +
                sections.filterKeys { !offline || it != PLAYLISTS_ID }.map { (id, label) -> sectionFolder(id, uiText(label)) } +
                libraries.filter { !offline }.map { (id, name) -> scopedFolder(account, LIBRARY_PREFIX, id, name) }

        private fun scopedFolder(account: SavedAudioAccount, prefix: String, id: String, name: String): MediaItem {
            val item = folder("$prefix${account.accountId}:${encodeLibraryId(id)}", name)
            val kind = when (prefix) {
                ARTIST_PREFIX -> CarArtKind.Artist
                ALBUM_PREFIX -> CarArtKind.Album
                SHOW_PREFIX, LOCAL_SHOW_PREFIX -> null
                PLAYLIST_PREFIX -> CarArtKind.Playlist
                else -> null
            }
            val result = if (kind == null) item else item.buildUpon().setMediaMetadata(
                item.mediaMetadata.buildUpon()
                    .setArtworkUri(app.carArtwork.uri(account, kind, id, name))
                    .setExtras(Bundle().apply {
                        putInt(EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
                        putInt(EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                    }).build(),
            ).build()
            scopedFolders[result.mediaId] = result
            return result
        }

        private fun sectionFolder(id: String, name: String): MediaItem {
            val icon = when (id) {
                ARTISTS_ID -> R.drawable.ic_car_artist
                ALBUMS_ID -> R.drawable.ic_car_album
                PLAYLISTS_ID -> R.drawable.ic_car_playlist
                SMART_LISTS_ID -> R.drawable.ic_shuffle
                QUEUE_ID -> R.drawable.ic_car_playlist
                else -> R.drawable.ic_car_music
            }
            val base = folder(id, name)
            val item = base.buildUpon().setMediaMetadata(base.mediaMetadata.buildUpon()
                .setArtworkUri(resourceIcon(icon)).build()).build()
            if (id == QUEUE_ID) {
                val preview = queuePreview?.takeIf { it.account == app.state().account } ?: return item
                return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                    .setSubtitle(preview.detail).build()).build()
            }
            if (id !in setOf(ARTISTS_ID, ALBUMS_ID, PLAYLISTS_ID)) return item
            return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(Bundle().apply {
                putInt(EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            }).build()).build()
        }

        private fun grouped(item: MediaItem, label: String): MediaItem =
            item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setExtras(Bundle(item.mediaMetadata.extras ?: Bundle.EMPTY).apply {
                    putString(EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, label)
                }).build()).build()

        private fun scopedId(account: SavedAudioAccount, mediaId: String): String? {
            val parts = mediaId.split(':', limit = 4)
            if (parts.size != 4 || parts[0] != "audiofonyx" || parts[2] != account.accountId) return null
            return decodeLibraryId(parts[3])
        }

        private fun rangePrefix() = "$QUEUE_RANGE_PREFIX$queueSessionId:${queueVersion()}:"

        private fun queueRange(id: String): IntRange? {
            if (!id.startsWith(QUEUE_RANGE_PREFIX)) return null
            val prefix = rangePrefix()
            if (!id.startsWith(prefix)) return null
            val parts = id.removePrefix(prefix).split(':', limit = 2)
            val first = parts.first().toIntOrNull() ?: return null
            val last = parts.getOrNull(1)?.toIntOrNull() ?: return null
            if (first < 0 || last < first || last >= player.mediaItemCount ||
                id != "$prefix$first:$last" || !queuedItemBelongsToAccount(first) ||
                !queuedItemBelongsToAccount(last)) return null
            return first..last
        }

        private fun queueChildCount(range: IntRange): Int =
            if (range.last - range.first < CAR_FOLDER_SIZE) range.last - range.first + 1
            else carRanges(range.first, range.last + 1).size

        private fun queueFolder(range: IntRange): MediaItem {
            val current = player.currentMediaItemIndex
            val selected = current in range && queuedItemBelongsToAccount(current)
            val upcoming = !selected && upcomingIndex in range && queuedItemBelongsToAccount(upcomingIndex)
            val position = when {
                selected -> current
                upcoming -> upcomingIndex
                else -> range.first
            }
            val source = player.getMediaItemAt(position).mediaMetadata
            val title = uiText(R.string.car_queue_range, range.first + 1, range.last + 1)
            val item = folder("${rangePrefix()}${range.first}:${range.last}", title)
            val marker = when {
                selected -> uiText(R.string.car_queue_current_position, position + 1)
                upcoming -> uiText(R.string.car_queue_next_position, position + 1)
                else -> null
            }
            val subtitle = listOfNotNull(marker, source.title).joinToString(" · ")
            return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                .setSubtitle(subtitle)
                .setArtworkUri(if (selected) resourceIcon(R.drawable.ic_current_track)
                    else source.artworkUri ?: resourceIcon(R.drawable.ic_car_playlist))
                .setExtras(Bundle().apply {
                    putInt(EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                    putInt(EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                }).build()).build()
        }

        private fun queueChildren(range: IntRange, allowRemoval: Boolean): List<MediaItem> {
            if (range.isEmpty()) return emptyList()
            val groups = carRanges(range.first, range.last + 1)
            return if (groups.isEmpty()) range.filter(::queuedItemBelongsToAccount).map { queueItem(it, allowRemoval) }
                else groups.filter { queuedItemBelongsToAccount(it.first) && queuedItemBelongsToAccount(it.last) }
                    .map(::queueFolder)
        }

        private fun queueItemPrefix(): String = "$QUEUE_ITEM_PREFIX$queueSessionId:${queueVersion()}:"

        private fun queueIndex(mediaId: String): Int? {
            val prefix = queueItemPrefix()
            val index = mediaId.removePrefix(prefix).toIntOrNull() ?: return null
            return index.takeIf { mediaId == "$prefix$it" && queuedItemBelongsToAccount(it) }
        }

        private fun queuedItemBelongsToAccount(index: Int): Boolean {
            if (index !in 0 until player.mediaItemCount) return false
            val account = app.state().account ?: return false
            return player.getMediaItemAt(index).mediaId.let(app::trackForMediaId)?.let(account::owns) == true
        }

        private fun queueItem(index: Int, allowRemoval: Boolean): MediaItem {
            val source = player.getMediaItemAt(index).mediaMetadata
            val metadata = source.buildUpon()
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setSupportedCommands(if (allowRemoval) listOf(REMOVE_QUEUE_ITEM) else emptyList())
            val label = if (index == player.currentMediaItemIndex)
                uiText(R.string.car_queue_current_position, index + 1)
            else if (index == upcomingIndex) uiText(R.string.car_queue_next_position, index + 1)
            else (index + 1).toString()
            val duration = source.durationMs?.takeIf { it > 0 }?.let(::playbackTime)
            metadata.setSubtitle(listOfNotNull(label, source.artist, duration, source.albumTitle)
                .filter { it.isNotBlank() }.distinct().joinToString(" · "))
            return MediaItem.Builder()
                .setMediaId("${queueItemPrefix()}$index")
                .setMediaMetadata(metadata.build())
                .build()
        }

        private companion object {
            const val MAX_PAGE_SIZE = 500
            const val ARTIST_ALBUM_PREVIEW_SIZE = 12
            const val ARTIST_SONG_PREVIEW_SIZE = 16
            const val DEFAULT_ROOT_LIMIT = 4
            const val RECENT_LIMIT = 50
            const val ROOT_ID = "audiofonyx:root"
            const val ARTISTS_ID = "audiofonyx:artists"
            const val ALBUMS_ID = "audiofonyx:albums"
            const val QUEUE_ID = "audiofonyx:queue"
            const val QUEUE_RANGE_PREFIX = "audiofonyx:queue-range:"
            const val QUEUE_ITEM_PREFIX = "audiofonyx:queue-item:"
            const val REMOVE_QUEUE_ITEM = "org.audiofonyx.app.REMOVE_QUEUE_ITEM"
            const val SMART_LISTS_ID = "audiofonyx:smart-lists"
            const val SMART_LIST_PREFIX = "audiofonyx:smart-list:"
            const val SEARCH_RESULT_PREFIX = "audiofonyx:search-result:"
            const val DOWNLOAD_ITEM_PREFIX = "audiofonyx:download:"
            const val DOWNLOAD_QUEUE_LIMIT = 100
            const val PODCASTS_ID = "audiofonyx:podcasts"
            const val LOCAL_SHOW_PREFIX = "audiofonyx:local-show:"
            const val SHOW_PREFIX = "audiofonyx:show:"
            const val PLAYLISTS_ID = "audiofonyx:playlists"
            const val BRANCH_PREFIX = "audiofonyx:browse:"
            const val SONGS_ID = "audiofonyx:songs"
            const val LIBRARY_PREFIX = "audiofonyx:library:"
            const val FAVORITES_PAGE_PREFIX = "audiofonyx:favorite-page:"
            const val PLAYLIST_PAGE_PREFIX = "audiofonyx:playlist-page:"
            const val PLAYLIST_PREFIX = "audiofonyx:playlist:"
            const val ARTIST_PREFIX = "audiofonyx:artist:"
            const val ARTIST_SONGS_PREFIX = "audiofonyx:artist-songs:"
            const val ALBUM_PREFIX = "audiofonyx:album:"

            fun encodeLibraryId(id: String): String = Base64.encodeToString(
                id.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
            )

            fun decodeLibraryId(id: String): String? = runCatching {
                Base64.decode(id, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING).toString(Charsets.UTF_8)
            }.getOrNull()
        }
    }
}

/** Player is owned by the service; account changes clear it on its application looper. */
object SharedPlayerRegistry {
    @Volatile private var player: Player? = null
    private var beforeAccountChange: (() -> Unit)? = null
    internal var isClearingForAccountChange = false
        private set

    fun attach(value: Player, checkpoint: () -> Unit) {
        player = value
        beforeAccountChange = checkpoint
    }

    fun detach(value: Player) {
        if (player === value) {
            player = null
            beforeAccountChange = null
        }
    }

    /** Call on the player's thread, which is the main one. */
    internal fun hasQueue(): Boolean = (player?.mediaItemCount ?: 0) > 0

    suspend fun clearQueue() = withContext(Dispatchers.Main.immediate) {
        beforeAccountChange?.invoke()
        isClearingForAccountChange = true
        try {
            player?.run {
                stop()
                clearMediaItems()
                repeatMode = Player.REPEAT_MODE_OFF
                shuffleModeEnabled = false
            }
        } finally {
            isClearingForAccountChange = false
        }
    }
}
