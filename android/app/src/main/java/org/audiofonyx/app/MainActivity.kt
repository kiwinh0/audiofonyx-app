package org.audiofonyx.app

import androidx.compose.runtime.derivedStateOf
import org.audiofonyx.app.playback.DownloadStatus
import kotlinx.coroutines.flow.first
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Network
import android.os.Bundle
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import org.audiofonyx.app.playback.DeviceQueueCommands
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.background
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.key
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.audiofonyx.app.playback.AudiofonyxPlaybackService
import org.audiofonyx.app.playback.RESUME_MEDIA_ID
import org.audiofonyx.app.playback.SavedPlayback
import org.audiofonyx.app.playback.SmartList
import org.audiofonyx.app.playback.owns
import org.audiofonyx.app.playback.removeQueueItem
import org.audiofonyx.app.playback.cycleQueueRepeat
import org.audiofonyx.app.playback.toggleQueueShuffle
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.FfiMusicEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PlaybackUiState(
    val title: String = uiText(R.string.ui_browse_no_playback),
    val artist: String = uiText(R.string.ui_browse_add_track_from_library),
    val album: String? = null,
    val artworkId: String? = null,
    val track: FfiTrack? = null,
    val positionMs: Long = 0,
    val sampledAtMs: Long = 0,
    val clockRunning: Boolean = false,
    val speed: Float = 1f,
    val durationMs: Long = 0,
    val canSeek: Boolean = false,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    val mediaId: String? = null,
    val connected: Boolean = false,
    val hasItem: Boolean = false,
    val canResume: Boolean = false,
    val resumeDetail: String? = null,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val canEditQueue: Boolean = false,
    val currentIndex: Int? = null,
    val queue: List<QueueRow> = emptyList(),
    val queueRevision: Int = 0,
    val error: String? = null,
)

internal fun PlaybackUiState.upcomingIndex(next: AudiofonyxApplication.Upcoming?): Int? {
    if (next == null || next.current != currentIndex || next.currentId != mediaId) return null
    return next.index.takeIf { queue.getOrNull(it)?.mediaId == next.mediaId }
}

internal data class QueueRow(
    val mediaId: String, val title: String, val details: String, val durationMs: Long?, val episode: Boolean,
)

internal sealed interface QueueAction {
    data class Play(val index: Int) : QueueAction
    data class Move(val from: Int, val to: Int) : QueueAction
    data class Remove(val index: Int) : QueueAction
    data object Clear : QueueAction
    data object KeepCurrent : QueueAction
}

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.activityContext(newBase))
    }

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller by mutableStateOf<MediaController?>(null)
    private var pendingVoiceRequest: MediaItem.RequestMetadata? = null
    private var playbackState by mutableStateOf(PlaybackUiState())
    private var restoring by mutableStateOf(true)
    private var restoreStarted = false
    private var accountState by mutableStateOf(AudioConnectionState())
    private data class PrivateConsent(val account: SavedAudioAccount, val network: Network)
    private var privateConsent by mutableStateOf<PrivateConsent?>(null)
    private data class ResumeKey(val account: SavedAudioAccount, val offline: Boolean, val revision: Int)
    private var resumeKey: ResumeKey? = null
    private var resumeJob: Job? = null
    private var resumeState: SavedPlayback? = null
    private var queueRevision = 0
    private val mainHandler = Handler(Looper.getMainLooper())

    private val playerListener = object : Player.Listener {
        private var playlistChanged = false

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) playlistChanged = true
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (player !== controller) return
            val refresh = playlistChanged || playbackState.queue.size != player.mediaItemCount
            playlistChanged = false
            updatePlaybackState(refreshQueue = refresh)
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            updatePlaybackState(refreshQueue = false)
            mainHandler.postDelayed(this, PROGRESS_REFRESH_MS)
        }
    }

    /** Android 13 hides the download notice until the person allows it, so ask when there is one to show. */
    private fun askForNotificationsOnFirstDownload() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val permission = android.Manifest.permission.POST_NOTIFICATIONS
        if (checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val app = application as AudiofonyxApplication
        lifecycleScope.launch {
            app.downloads.status.first { statuses -> statuses.values.any { it == DownloadStatus.Queued } }
            // Android shows the question at most twice and then answers by itself.
            requestPermissions(arrayOf(permission), 0)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receiveVoiceSearch(intent)
        enableEdgeToEdge()
        askForNotificationsOnFirstDownload()
        setContent {
            val app = application as AudiofonyxApplication
            val appearance by app.appearance.state.collectAsState()
            AudiofonyxTheme(appearance) {
                val latest by app.connection.collectAsState()
                LaunchedEffect(latest, accountState, restoring) {
                    if (!restoring && !accountState.busy && latest.account != null &&
                        latest.account == accountState.account &&
                        latest.selectedLibraryId == accountState.selectedLibraryId &&
                        latest.offlineOnly == accountState.offlineOnly &&
                        latest.refreshRevision > accountState.refreshRevision
                    ) accountState = latest
                    // The app reconnects by itself, and an account change outlives the screen.
                    else if (!restoring && !accountState.busy && !latest.busy &&
                        (latest.account != accountState.account || latest.offlineOnly != accountState.offlineOnly)
                    ) accountState = latest
                    // A rejected token changes nothing but the message, and it has to be seen.
                    else if (latest.account == accountState.account && !accountState.busy &&
                        latest.message == uiText(R.string.ui_browse_token_rejected) && latest.message != accountState.message
                    ) {
                        accountState = accountState.copy(message = latest.message)
                        android.widget.Toast.makeText(this@MainActivity, latest.message, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                val consentRequest by app.consentRequest.collectAsState()
                LaunchedEffect(consentRequest, restoring, accountState.busy) {
                    val required = consentRequest
                    if (required != null && !restoring && !accountState.busy) {
                        promptPrivateNetwork(app, required, app.state().account?.accountId)
                    }
                }
                if (restoring) OpeningLibrary() else AudiofonyxHome(
                    state = playbackState,
                    accountState = accountState,
                    app = app,
                    onProbeServer = app::probeAudioFonyx,
                    onConnect = ::connectAudioFonyx,
                    onSelectLibrary = ::loadLibrary,
                    onSelectAccount = { selectAccount(it) },
                    onRenameAccount = { id, name -> manageAccount { renameSavedAccount(id, name) } },
                    onRemoveAccount = { id -> manageAccount { removeSavedAccount(id) } },
                    onRefresh = ::refreshLibrary,
                    onReconnect = { restoreSavedAccount(force = true) },
                    onPlayTrack = ::playTrack,
                    onPlayEpisode = { track, ms -> startCollection(listOf(track), 0, ms) },
                    onPlayCollection = ::playCollection,
                    onQueueTrack = ::queueTrack,
                    onQueueAction = ::manageQueue,
                    deviceQueueAvailable = controller?.let { active ->
                        active.availableSessionCommands.contains(DeviceQueueCommands.Preview) &&
                            active.availableSessionCommands.contains(DeviceQueueCommands.Copy)
                    } == true,
                    deviceQueueCanPublish = controller?.availableSessionCommands?.contains(DeviceQueueCommands.Save) == true,
                    deviceQueuePaused = controller?.playWhenReady == false && !playbackState.buffering && !playbackState.isPlaying,
                    sendDeviceQueueCommand = ::sendDeviceQueueCommand,
                    onPrevious = { controller?.seekToPreviousMediaItem() },
                    onPlayPause = ::togglePlayback,
                    onRepeat = ::cycleRepeat,
                    onShuffle = ::toggleShuffle,
                    onNext = { controller?.seekToNextMediaItem() },
                    onSeek = { position -> controller?.seekTo(position) },
                    onSpeed = { speed -> controller?.setPlaybackSpeed(speed) },
                )
                privateConsent?.let { consent ->
                    AlertDialog(
                        onDismissRequest = { closeConsent(consent, declined = true) },
                        title = { Text(stringResource(R.string.connect_confirm_private)) },
                        text = { Text(uiText(R.string.ui_browse_private_consent_detail, consent.account.displayName, consent.account.endpoint)) },
                        confirmButton = {
                            TextButton(onClick = {
                                closeConsent(consent, declined = false)
                                selectAccount(consent.account.accountId, consent.network)
                            }) { Text(uiText(R.string.ui_browse_trust_and_connect)) }
                        },
                        dismissButton = {
                            TextButton(onClick = { closeConsent(consent, declined = true) }) { Text(uiText(R.string.ui_cancel)) }
                        },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveVoiceSearch(intent)
    }

    private fun receiveVoiceSearch(intent: Intent?) {
        if (intent?.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) return
        pendingVoiceRequest = MediaItem.RequestMetadata.Builder()
            .setSearchQuery(intent.getStringExtra(SearchManager.QUERY).orEmpty())
            .setExtras(intent.extras)
            .build()
        dispatchVoiceSearch()
    }

    private fun dispatchVoiceSearch() {
        val player = controller ?: return
        val request = pendingVoiceRequest ?: return
        pendingVoiceRequest = null
        player.setMediaItem(MediaItem.Builder().setRequestMetadata(request).build())
        player.prepare()
        player.play()
    }

    override fun onStart() {
        super.onStart()
        (application as AudiofonyxApplication).checkCredential()
        connectController()
        if (restoreStarted && !restoring && !accountState.busy) {
            val app = application as AudiofonyxApplication
            val current = app.state()
            if (current.account != null && current.account != accountState.account) accountState = current
            app.allowConsentRequest()
            app.resumeDownloads()
        }
        if (!restoreStarted) {
            restoreStarted = true
            restoreSavedAccount()
        }
        mainHandler.post(progressTicker)
    }

    override fun onStop() {
        mainHandler.removeCallbacks(progressTicker)
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        playbackState = PlaybackUiState()
        resumeJob?.cancel()
        resumeJob = null
        resumeKey = null
        resumeState = null
        super.onStop()
    }

    private fun connectController() {
        val token = SessionToken(this, ComponentName(this, AudiofonyxPlaybackService::class.java))
        val future = MediaController.Builder(this, token)
            .setListener(object : MediaController.Listener {
                @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
                override fun onError(controller: MediaController, sessionError: SessionError) {
                    android.widget.Toast.makeText(this@MainActivity, sessionError.message, android.widget.Toast.LENGTH_LONG).show()
                }
            })
            .buildAsync()
        controllerFuture = future
        Futures.addCallback(future, object : FutureCallback<MediaController> {
            override fun onSuccess(value: MediaController?) {
                if (controllerFuture !== future) return
                if (value == null) {
                    playbackState = PlaybackUiState(error = uiText(R.string.ui_browse_player_connect_failed))
                    return
                }
                if (isFinishing) {
                    return
                }
                controller = value
                value.addListener(playerListener)
                updatePlaybackState()
                dispatchVoiceSearch()
            }

            override fun onFailure(error: Throwable) {
                if (controllerFuture === future && !isFinishing) {
                    playbackState = PlaybackUiState(error = uiText(R.string.ui_browse_player_connect_failed))
                }
            }
        }, MoreExecutors.directExecutor())
    }

    private fun connectAudioFonyx(endpoint: String, alias: String, secret: SignInSecret, saved: SavedAudioAccount?, privateHttpConfirmed: Boolean, changeAddress: Boolean) {
        val app = application as AudiofonyxApplication
        accountState = accountState.copy(busy = true, message = getString(R.string.connect_app))
        lifecycleScope.launch {
            accountState = try {
                app.detached { signInAudioFonyx(endpoint, alias, secret, saved, privateHttpConfirmed, changeAddress) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: CoreException.TotpRequired) {
                app.state().copy(busy = false, needsCode = true, message = getString(R.string.connect_code_needed))
            } catch (_: CoreException.SignInRejected) {
                app.state().copy(busy = false, needsCode = accountState.needsCode, message = getString(R.string.connect_rejected))
            } catch (_: CoreException.TooManyAttempts) {
                app.state().copy(busy = false, needsCode = accountState.needsCode, message = getString(R.string.connect_too_many))
            } catch (_: AccountIdentityMismatch) {
                app.state().copy(busy = false, message = getString(R.string.connection_wrong_account))
            } catch (_: ServerIdentityMismatch) {
                app.state().copy(busy = false, message = getString(R.string.alias_identity_mismatch))
            } catch (_: UnverifiedServerAlias) {
                app.state().copy(busy = false, message = getString(R.string.alias_missing_identity))
            } catch (_: DuplicateServerAlias) {
                app.state().copy(busy = false, message = getString(R.string.alias_duplicate))
            } catch (_: Exception) {
                app.state().copy(busy = false, message = getString(R.string.connect_failed))
            }
        }
    }

    private fun loadLibrary(libraryId: String) {
        lifecycleScope.launch {
            accountState = accountState.copy(busy = true, message = uiText(R.string.ui_browse_loading_library))
            accountState = try {
                (application as AudiofonyxApplication).selectLibrary(libraryId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                accountState.copy(busy = false, message = uiText(R.string.ui_browse_library_load_failed))
            }
        }
    }

    private fun closeConsent(consent: PrivateConsent, declined: Boolean) {
        privateConsent = null
        (application as AudiofonyxApplication)
            .closeConsentRequest(if (declined) consent.account.endpoint to consent.network else null)
    }

    private fun promptPrivateNetwork(
        app: AudiofonyxApplication, required: PrivateNetworkConsentRequired, accountId: String? = null,
    ) {
        val account = if (accountId == null) app.lastSavedAccount()
            else app.savedAccounts().firstOrNull { it.accountId == accountId }
        val network = required.network
        if (account?.endpoint == required.endpoint && network != null) {
            privateConsent = PrivateConsent(account, network)
        }
    }

    private fun restoreSavedAccount(force: Boolean = false) {
        lifecycleScope.launch {
            val app = application as AudiofonyxApplication
            accountState = try {
                app.reconnectSavedAccount(force)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (required: PrivateNetworkConsentRequired) {
                promptPrivateNetwork(app, required)
                app.state().copy(busy = false)
            } catch (_: Exception) {
                app.state().copy(
                    availableAccounts = runCatching { app.savedAccounts() }.getOrDefault(emptyList()),
                    busy = false,
                    message = app.state().message ?: uiText(R.string.ui_browse_saved_account_restore_failed),
                )
            } finally {
                restoring = false
            }
        }
    }

    private fun selectAccount(accountId: String, confirmedNetwork: Network? = null) {
        lifecycleScope.launch {
            val app = application as AudiofonyxApplication
            accountState = accountState.copy(busy = true, message = uiText(R.string.ui_browse_switching_account))
            accountState = try {
                app.detached { selectSavedAccount(accountId, confirmedNetwork) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (required: PrivateNetworkConsentRequired) {
                promptPrivateNetwork(app, required, accountId)
                app.state().copy(busy = false)
            } catch (_: Exception) {
                app.state().copy(availableAccounts = app.savedAccounts(), busy = false, message = app.state().message ?: uiText(R.string.ui_browse_saved_account_open_failed))
            }
        }
    }

    private fun manageAccount(change: suspend AudiofonyxApplication.() -> AudioConnectionState) {
        lifecycleScope.launch {
            val app = application as AudiofonyxApplication
            accountState = accountState.copy(busy = true)
            accountState = try {
                app.detached(change)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                app.state().copy(busy = false, message = uiText(R.string.ui_browse_changes_save_failed))
            }
        }
    }

    private fun refreshLibrary() {
        lifecycleScope.launch {
            accountState = accountState.copy(busy = true, message = uiText(R.string.ui_browse_syncing_library))
            accountState = try {
                (application as AudiofonyxApplication).refreshLibrary()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                accountState.copy(busy = false, message = uiText(R.string.ui_browse_sync_library_failed))
            }
        }
    }

    private fun togglePlayback() {
        val player = controller ?: return
        if (playbackState.canResume && player.currentMediaItem == null) {
            val item = MediaItem.Builder().setMediaId(RESUME_MEDIA_ID).build()
            player.setMediaItem(item)
            player.prepare()
            player.play()
        } else if (player.playbackState == Player.STATE_ENDED && player.mediaItemCount > 0) {
            player.seekToDefaultPosition(0)
            player.play()
        } else if (player.playWhenReady) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }

    private fun cycleRepeat() {
        controller?.cycleQueueRepeat()
    }

    private fun toggleShuffle() {
        controller?.toggleQueueShuffle()
    }

    private fun playTrack(track: FfiTrack) = playCollection(listOf(track), 0)

    private fun playCollection(tracks: List<FfiTrack>, position: Int) {
        val app = application as AudiofonyxApplication
        val account = app.state().account ?: return
        val track = tracks.getOrNull(position) ?: return
        val positionMs = app.savedPlayback(account)?.takeIf {
            track.releaseKind == "podcast" && it.currentTrack.id == track.id
        }?.positionMs ?: 0L
        startCollection(tracks, position, positionMs)
    }

    private fun startCollection(tracks: List<FfiTrack>, position: Int, positionMs: Long) {
        val player = controller ?: return
        val app = application as AudiofonyxApplication
        val account = app.state().account ?: return
        if (position !in tracks.indices || tracks.any { !account.owns(it) }) return
        player.setMediaItems(tracks.map(app::mediaItemFor), position, positionMs)
        player.prepare()
        player.play()
    }

    private suspend fun sendDeviceQueueCommand(command: SessionCommand, arguments: Bundle): SessionResult? {
        val active = controller ?: return null
        if (!active.availableSessionCommands.contains(command)) return null
        val future = active.sendCustomCommand(command, arguments)
        return suspendCancellableCoroutine { continuation ->
            future.addListener({
                if (continuation.isActive) continuation.resume(runCatching { future.get() }.getOrNull())
            }, androidx.core.content.ContextCompat.getMainExecutor(this))
        }
    }

    private fun queueTrack(track: FfiTrack, playNext: Boolean) {
        val player = controller ?: return
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
        val app = application as AudiofonyxApplication
        val account = app.state().account ?: return
        if (!account.owns(track)) return
        val item = app.mediaItemFor(track)
        if (playNext && player.mediaItemCount > 0) {
            player.addMediaItem(player.currentMediaItemIndex + 1, item)
        } else {
            player.addMediaItem(item)
        }
    }

    private fun manageQueue(revision: Int, action: QueueAction) {
        val player = controller ?: return
        if (revision != playbackState.queueRevision) return
        val indices = 0 until player.mediaItemCount
        if (action is QueueAction.Play) {
            if (action.index in indices && player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM)) {
                player.seekToDefaultPosition(action.index)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            return
        }
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return
        when (action) {
            is QueueAction.Move -> if (action.from in indices && action.to in indices) {
                player.moveMediaItem(action.from, action.to)
            }
            is QueueAction.Remove -> player.removeQueueItem(action.index)
            QueueAction.Clear -> {
                player.pause()
                player.clearMediaItems()
            }
            QueueAction.KeepCurrent -> {
                val current = player.currentMediaItemIndex
                if (current !in indices) return
                if (current < indices.last) player.removeMediaItems(current + 1, player.mediaItemCount)
                if (current > 0) player.removeMediaItems(0, current)
            }
            is QueueAction.Play -> Unit
        }
    }

    private fun updatePlaybackState(refreshQueue: Boolean = true) {
        val player = controller ?: return
        val item: MediaItem? = player.currentMediaItem
        val app = application as AudiofonyxApplication
        val state = app.state()
        val account = state.account
        val key = if (item == null && account != null && !state.busy) {
            val offline = state.offlineOnly || !app.hasPlaybackNetwork()
            ResumeKey(account, offline, if (offline) app.downloads.storageRevision.value else 0)
        } else null
        if (resumeKey != key) {
            resumeJob?.cancel()
            resumeKey = key
            resumeState = null
            if (key != null) {
                resumeJob = lifecycleScope.launch {
                    val preview = withContext(Dispatchers.IO) {
                        runCatching { app.savedPlayback(key.account, downloadedOnly = key.offline) }.getOrNull()
                    }
                    if (resumeKey == key && controller === player) {
                        resumeState = preview
                        updatePlaybackState(refreshQueue = false)
                    }
                }
            }
        }
        val saved = resumeState
        val savedTrack = saved?.currentTrack
        val duration = player.duration.takeIf { it > 0 } ?: 0L
        val selectedTrack = item?.mediaId?.let(app::trackForMediaId) ?: savedTrack
        playbackState = PlaybackUiState(
            title = item?.mediaMetadata?.title?.toString()?.takeIf(String::isNotBlank) ?: savedTrack?.title ?: uiText(R.string.ui_browse_no_playback),
            artist = item?.mediaMetadata?.artist?.toString()?.takeIf(String::isNotBlank) ?: savedTrack?.artist ?: "AudioFonyx",
            album = item?.mediaMetadata?.albumTitle?.toString() ?: savedTrack?.album,
            artworkId = selectedTrack?.let(app::artworkAlbumId),
            track = selectedTrack,
            positionMs = saved?.positionMs ?: player.currentPosition.coerceAtLeast(0L),
            sampledAtMs = android.os.SystemClock.elapsedRealtime(),
            clockRunning = player.isPlaying,
            speed = player.playbackParameters.speed,
            durationMs = savedTrack?.durationSeconds?.times(1_000)?.toLong() ?: duration,
            canSeek = player.isCurrentMediaItemSeekable && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM),
            isPlaying = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            buffering = player.playbackState == Player.STATE_BUFFERING,
            ended = player.playbackState == Player.STATE_ENDED,
            mediaId = item?.mediaId,
            connected = true,
            hasItem = item != null,
            canResume = saved != null,
            resumeDetail = saved?.detail(),
            repeatMode = saved?.repeatMode ?: player.repeatMode,
            shuffle = saved?.shuffle ?: player.shuffleModeEnabled,
            hasPrevious = player.mediaItemCount > 0 && player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
            hasNext = player.hasNextMediaItem(),
            canEditQueue = player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS),
            error = player.playerError?.let { error ->
                val unavailable = generateSequence<Throwable>(error) { it.cause }
                    .any { it is org.audiofonyx.app.playback.SeekableMp3Unavailable }
                uiText(if (unavailable) R.string.ui_seekable_mp3_failed else R.string.ui_browse_track_play_failed)
            },
            currentIndex = player.currentMediaItemIndex.takeIf { it in 0 until player.mediaItemCount },
            queueRevision = if (refreshQueue) ++queueRevision else queueRevision,
            queue = if (!refreshQueue) playbackState.queue else List(player.mediaItemCount) { index ->
                val queued = player.getMediaItemAt(index)
                val metadata = queued.mediaMetadata
                QueueRow(
                    mediaId = queued.mediaId,
                    title = metadata.title?.toString()?.takeIf(String::isNotBlank) ?: uiText(R.string.ui_browse_track_index, index + 1),
                    details = listOfNotNull(metadata.artist, metadata.albumTitle)
                        .map { it.toString().trim() }.filter(String::isNotBlank).distinct().joinToString(" · "),
                    durationMs = metadata.durationMs?.takeIf { it > 0 },
                    episode = metadata.mediaType == androidx.media3.common.MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE,
                )
            },
        )
    }

    private companion object {
        const val PROGRESS_REFRESH_MS = 500L
    }
}

private val MusicEntrySaver = listSaver<FfiMusicEntry?, String>(
    save = { entry -> entry?.let { listOf(it.id, it.name) }.orEmpty() },
    restore = { (id, name) -> FfiMusicEntry(id, name) },
)

@Composable
private fun AudiofonyxHome(
    state: PlaybackUiState,
    accountState: AudioConnectionState,
    app: AudiofonyxApplication,
    onProbeServer: suspend (String) -> String,
    onConnect: (String, String, SignInSecret, SavedAudioAccount?, Boolean, Boolean) -> Unit,
    onSelectLibrary: (String) -> Unit,
    onSelectAccount: (String) -> Unit,
    onRenameAccount: (String, String) -> Unit,
    onRemoveAccount: (String) -> Unit,
    onRefresh: () -> Unit,
    onReconnect: () -> Unit,
    onPlayTrack: (FfiTrack) -> Unit,
    onPlayEpisode: (FfiTrack, Long) -> Unit,
    onPlayCollection: (List<FfiTrack>, Int) -> Unit,
    onQueueTrack: (FfiTrack, Boolean) -> Unit,
    onQueueAction: (Int, QueueAction) -> Unit,
    deviceQueueAvailable: Boolean,
    deviceQueueCanPublish: Boolean,
    deviceQueuePaused: Boolean,
    sendDeviceQueueCommand: suspend (SessionCommand, Bundle) -> SessionResult?,
    onPrevious: () -> Unit,
    onPlayPause: () -> Unit,
    onRepeat: () -> Unit,
    onShuffle: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onSpeed: (Float) -> Unit,
) {
    var showPlayer by rememberSaveable(accountState.account?.credentialReference) { mutableStateOf(false) }
    var endpoint by rememberSaveable { mutableStateOf("") }
    val privateHttp = remember(endpoint) {
        runCatching { app.core.validateServerEndpoint(endpoint).startsWith("http://") }
            .getOrDefault(endpoint.trim().startsWith("http:", ignoreCase = true))
    }
    var privateHttpConfirmed by remember(endpoint) { mutableStateOf(false) }
    var probeFailed by remember { mutableStateOf(false) }
    var connectionFeedback by remember { mutableStateOf<String?>(null) }
    var checkRequested by remember { mutableStateOf(false) }
    var serverName by rememberSaveable { mutableStateOf("") }
    val password = remember(accountState.account?.accountId) { TextFieldState() }
    val token = remember(accountState.account?.accountId) { TextFieldState() }
    var useToken by rememberSaveable { mutableStateOf(false) }
    var username by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var welcomed by rememberSaveable { mutableStateOf(false) }
    fun forgetSecrets() {
        password.clearText()
        token.clearText()
        code = ""
    }
    var showAddAccount by rememberSaveable { mutableStateOf(false) }
    var destination by rememberSaveable(accountState.account?.credentialReference) { mutableStateOf(HomeDestination.Home) }
    var selectedAlbum by rememberSaveable(accountState.account?.credentialReference, accountState.selectedLibraryId,
        accountState.offlineOnly, stateSaver = MusicEntrySaver) {
        mutableStateOf<FfiMusicEntry?>(null)
    }
    var collection by rememberSaveable(accountState.account?.accountId, accountState.offlineOnly) {
        mutableStateOf(if (accountState.offlineOnly) LibrarySection.Downloads else LibrarySection.Albums)
    }
    // The state can come back in a new process that starts in the other mode.
    var sectionOffline by rememberSaveable { mutableStateOf(accountState.offlineOnly) }
    LaunchedEffect(accountState.offlineOnly) {
        if (sectionOffline != accountState.offlineOnly) {
            sectionOffline = accountState.offlineOnly
            collection = if (accountState.offlineOnly) LibrarySection.Downloads else LibrarySection.Albums
        }
    }
    var selectedMix by rememberSaveable(accountState.account, accountState.offlineOnly) { mutableStateOf<SmartList?>(null) }
    var selectedArtist by rememberSaveable(accountState.account, stateSaver = MusicEntrySaver) { mutableStateOf<FfiMusicEntry?>(null) }
    var favoriteView by rememberSaveable(accountState.account) { mutableStateOf(FavoriteView.Tracks) }

    fun openSection(section: LibrarySection, album: FfiMusicEntry? = null, mix: SmartList? = null) {
        selectedMix = mix
        selectedAlbum = album
        selectedArtist = null
        collection = section
        destination = section.home
    }
    // The section shown always belongs to the open destination.
    val section = if (collection.home == destination) collection else when {
        destination == HomeDestination.Podcasts -> LibrarySection.Podcasts
        destination == HomeDestination.Collection -> LibrarySection.Playlists
        else -> LibrarySection.Albums
    }
    var communityPage by rememberSaveable(accountState.account, accountState.offlineOnly) { mutableStateOf<CommunityPage?>(null) }
    var communityDraft by rememberSaveable(accountState.account, accountState.offlineOnly, stateSaver = MusicRequestDraftSaver) { mutableStateOf<MusicRequestDraft?>(null) }
    var notificationAlbum by rememberSaveable(accountState.account, accountState.offlineOnly) { mutableStateOf(false) }
    var showAccountMenu by remember(accountState.account) { mutableStateOf(false) }
    var settingsOpen by rememberSaveable(accountState.account?.credentialReference) { mutableStateOf(false) }
    val searchSession = remember(accountState.account, accountState.selectedLibraryId, accountState.offlineOnly) { SearchSession() }
    var showServerHelp by remember { mutableStateOf(false) }
    val signedIn = accountState.account?.credentialReference
    var lastSignedIn by rememberSaveable { mutableStateOf(signedIn) }
    LaunchedEffect(signedIn) {
        if (signedIn != null && signedIn != lastSignedIn) showAddAccount = false
        lastSignedIn = signedIn
    }
    val hasAccounts = accountState.account != null || accountState.availableAccounts.isNotEmpty()
    val showConnection = !hasAccounts || showAddAccount
    var target by rememberSaveable { mutableStateOf<String?>(null) }
    val savedTarget = accountState.availableAccounts.firstOrNull { it.credentialReference == target }
    var editingAddress by rememberSaveable { mutableStateOf(false) }
    var confirmAddressChange by remember { mutableStateOf(false) }
    LaunchedEffect(target, savedTarget) {
        if (target != null && savedTarget == null) {
            showAddAccount = false
            target = null
        }
    }
    val addAccount: () -> Unit = {
        target = null
        editingAddress = false
        confirmAddressChange = false
        connectionFeedback = null
        checkRequested = false
        endpoint = ""
        serverName = ""
        showServerHelp = false
        forgetSecrets()
        username = ""
        showAddAccount = true
    }
    val reconnect: (SavedAudioAccount, Boolean) -> Unit = { saved, changeAddress ->
        target = saved.credentialReference
        editingAddress = changeAddress
        confirmAddressChange = false
        endpoint = saved.endpoint
        serverName = saved.displayName
        forgetSecrets()
        username = saved.username
        checkRequested = false
        connectionFeedback = null
        showServerHelp = false
        showAddAccount = true
    }
    val checkingMessage = stringResource(R.string.connect_checking)
    val invalidAddressHint = stringResource(R.string.connect_invalid_address)
    val unexpectedServerHint = stringResource(R.string.connect_unexpected_server)
    val unreachableServerHint = stringResource(R.string.connect_unreachable)
    val serverFoundPattern = stringResource(R.string.connect_found)
    LaunchedEffect(checkRequested, endpoint, showConnection) {
        if (!checkRequested || !showConnection) return@LaunchedEffect
        probeFailed = true
        connectionFeedback = try {
            val name = onProbeServer(endpoint)
            probeFailed = false
            serverFoundPattern.replace("{name}", name)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: CoreException.InvalidEndpoint) {
            invalidAddressHint
        } catch (_: CoreException.UnexpectedServer) {
            unexpectedServerHint
        } catch (_: Exception) {
            unreachableServerHint
        }
        checkRequested = false
    }
    fun leaveConnection() {
        if (accountState.busy) return
        target = null
        editingAddress = false
        confirmAddressChange = false
        forgetSecrets()
        showAddAccount = false
        checkRequested = false
        connectionFeedback = null
        showServerHelp = false
    }
    LaunchedEffect(showConnection) { if (!showConnection) forgetSecrets() }
    // A token is used once and cleared; a password stays for the code or a retry.
    fun submit(changeAddress: Boolean) {
        val secret = if (useToken) SignInSecret.Token(token.text.toString())
            else SignInSecret.Password(username.trim(), password.text.toString(), code)
        onConnect(endpoint, serverName, secret, savedTarget, privateHttpConfirmed, changeAddress)
        token.clearText()
        code = ""
    }
    if (!hasAccounts && !welcomed) {
        WelcomeScreen { welcomed = true }
        return
    }
    if (confirmAddressChange && editingAddress && savedTarget != null) {
        AlertDialog(
            onDismissRequest = { confirmAddressChange = false },
            title = { Text(stringResource(R.string.alias_change)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.alias_review, savedTarget.endpoint, endpoint.trim()))
                    Text(stringResource(R.string.alias_clone_warning))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmAddressChange = false
                    submit(changeAddress = true)
                }) { Text(stringResource(R.string.alias_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmAddressChange = false }) { Text(stringResource(R.string.connection_cancel)) }
            },
        )
    }

    BackHandler(showAddAccount && hasAccounts, onBack = ::leaveConnection)
    BackHandler(!hasAccounts) { welcomed = false }
    BackHandler(!showConnection && !showPlayer && destination != HomeDestination.Home) {
        destination = HomeDestination.Home
    }
    val inCollection = destination == HomeDestination.Collection && section != LibrarySection.Playlists
    BackHandler(!showConnection && !showPlayer && inCollection) { openSection(LibrarySection.Playlists) }
    val stage = remember { PageStage() }
    val screenScroll = rememberScrollState()
    var viewport by remember { mutableIntStateOf(0) }
    var dockHeight by remember { mutableIntStateOf(0) }
    val page = stage.header
    LaunchedEffect(page?.cover, page?.backLabel) { screenScroll.scrollTo(0) }
    LaunchedEffect(destination, showConnection, section, selectedAlbum, communityPage) { screenScroll.scrollTo(0) }
    LaunchedEffect(accountState.offlineOnly) {
        if (accountState.offlineOnly && destination in listOf(HomeDestination.Discover, HomeDestination.Podcasts,
                HomeDestination.Notifications, HomeDestination.Profile, HomeDestination.Server)) destination = HomeDestination.Home
    }
    val thumbnails = remember(accountState.account) { android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(20) }
    val accountForArt = accountState.account
    val coverCache = remember(accountForArt) { android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(4) }
    val artworkTrack = state.track
    val picture = if (accountForArt != null && artworkTrack != null && accountForArt.owns(artworkTrack)) {
        rememberArtwork(app, accountForArt, state.artworkId ?: artworkTrack.id.takeIf { artworkTrack.hasCover },
            coverCache, if (state.artworkId == null) org.audiofonyx.app.playback.CarArtKind.Track
            else org.audiofonyx.app.playback.CarArtKind.Album, maxPixels = 800)
    } else null
    ConnectionTheme(active = showConnection) { ListeningAtmosphere(picture) {
        CompositionLocalProvider(
            LocalListeningAccount provides accountState.account?.let { app to it },
            LocalTrackCovers provides thumbnails,
        ) {
            val shell = accountState.account?.takeIf { !showConnection }
            val density = LocalDensity.current
            val keyboard = WindowInsets.ime.getBottom(density) > 0
            val overCover = shell != null && page?.cover == true
            // Past the cover the header becomes the usual one, so nothing slides under its buttons.
            val onCover by remember(density) { derivedStateOf { screenScroll.value < with(density) { 165.dp.toPx() } } }
            if (shell != null) StatusBarIcons(overCover && onCover)
            val room = with(density) { (viewport - if (keyboard) 0 else dockHeight).toDp() }
            CompositionLocalProvider(
                LocalPageStage provides stage,
                LocalPageHeight provides if (viewport == 0) 480.dp else room.coerceAtLeast(240.dp),
            ) { Box(Modifier.fillMaxSize().then(if (showConnection) Modifier.background(ConnectionBackground) else Modifier.libraryLight()).imePadding()) {
            Column(Modifier.fillMaxSize().then(if (shell == null) Modifier.safeDrawingPadding()
                else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))),
                horizontalAlignment = Alignment.CenterHorizontally) {
                val leave = page?.back ?: if (destination.inBar) null else ({ destination = HomeDestination.Home })
                val header: @Composable () -> Unit = {
                    if (shell != null) AppHeader(
                        page?.title ?: stringResource(destination.label), shell, leave, page?.backLabel, overCover && onCover,
                        (if (overCover && !onCover) Modifier.background(headerWash()) else Modifier).statusBarsPadding(),
                        search = { destination = HomeDestination.Search },
                        menu = { showAccountMenu = true },
                    )
                }
                if (!overCover) header()
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                Column(
                    modifier = Modifier
                        .widthIn(max = if (accountState.account == null || showConnection || destination == HomeDestination.Accounts) 560.dp else 1040.dp)
                        .fillMaxSize()
                        .pageEntrance(if (showConnection) "connect" else destination.name,
                            if (destination.inBar) selectedAlbum?.id ?: section.name else null)
                        .onSizeChanged { viewport = it.height }
                        .nestedScroll(remember(screenScroll) { PageFirstScroll(screenScroll) })
                        .verticalScroll(screenScroll)
                        .padding(horizontal = PageMargin),
                    verticalArrangement = Arrangement.Top,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (showConnection) {
                        val focus = LocalFocusManager.current
                        IconButton(
                            onClick = { if (hasAccounts) leaveConnection() else welcomed = false },
                            enabled = !accountState.busy, modifier = Modifier.align(Alignment.Start),
                        ) { Icon(painterResource(R.drawable.ic_back), stringResource(R.string.connect_back)) }
                        if (savedTarget != null) SavedServerHeader(savedTarget, editingAddress)
                        else ScreenHeading(stringResource(R.string.connect_title), null)
                        OutlinedTextField(
                            value = endpoint,
                            readOnly = savedTarget != null && !editingAddress,
                            enabled = !accountState.busy,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                            onValueChange = {
                                if (endpoint != it) forgetSecrets()
                                endpoint = it
                                checkRequested = false
                                connectionFeedback = null
                            },
                            label = { Text(stringResource(R.string.connect_address)) },
                            placeholder = { Text("http://192.168.1.10:8080") },
                            supportingText = {
                                Text(stringResource(R.string.connect_address_help))
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = { showServerHelp = !showServerHelp }) {
                            Text(if (showServerHelp) stringResource(R.string.connect_hide_help) else stringResource(R.string.connect_find_server))
                        }
                        if (showServerHelp) Notice(stringResource(R.string.connect_server_help))
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                focus.clearFocus()
                                checkRequested = !checkRequested
                                connectionFeedback = if (checkRequested) checkingMessage else null
                            },
                            enabled = endpoint.isNotBlank() && !accountState.busy,
                        ) { Text(if (checkRequested) stringResource(R.string.connect_cancel_check) else stringResource(R.string.connect_check)) }
                        connectionFeedback?.let { Notice(it, busy = checkRequested, error = probeFailed && !checkRequested) }
                        if (savedTarget == null) OutlinedTextField(serverName, { serverName = it }, label = { Text(stringResource(R.string.connect_server_name)) },
                            enabled = !accountState.busy, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        AccessFields(
                            useToken, { useToken = it }, username, { username = it }, password, token,
                            code, { code = it }, accountState.needsCode, !accountState.busy,
                        )
                        if (privateHttp) {
                            Notice(stringResource(R.string.connect_http_notice))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = privateHttpConfirmed,
                                    onCheckedChange = { privateHttpConfirmed = it },
                                    enabled = !accountState.busy,
                                )
                                Text(stringResource(R.string.connect_trust))
                            }
                        }
                        Button(
                            onClick = {
                                focus.clearFocus()
                                if (editingAddress) confirmAddressChange = true
                                else {
                                    submit(changeAddress = false)
                                }
                            },
                            enabled = !accountState.busy && !checkRequested && endpoint.isNotBlank() &&
                                (if (useToken) token.text.isNotBlank() else username.isNotBlank() && password.text.isNotEmpty()) &&
                                (!privateHttp || privateHttpConfirmed) &&
                                (!editingAddress || runCatching { app.core.validateServerEndpoint(endpoint) }.getOrNull()
                                    ?.let { it != savedTarget?.endpoint } == true),
                            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 52.dp),
                        ) {
                            Text(when {
                                accountState.busy -> stringResource(R.string.connection_connecting)
                                editingAddress -> stringResource(R.string.alias_change)
                                else -> stringResource(R.string.connect_sign_in)
                            })
                        }
                    }
                    val account = accountState.account
                    if (account != null && !showAddAccount) {
                        val offlineNotice: @Composable () -> Unit = {
                            if (accountState.offlineOnly) FilledTonalButton(onClick = onReconnect, enabled = !accountState.busy,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                                Text(if (accountState.busy) uiText(R.string.ui_browse_offline_wait) else uiText(R.string.ui_browse_offline_reconnect))
                            }
                        }
                        if (destination != HomeDestination.Home && page?.cover != true) offlineNotice()
                        when (destination) {
                            HomeDestination.Home -> key(account) {
                                ListeningHome(app, account, accountState, state, picture, onPlayPause, { showPlayer = true }, onPlayCollection,
                                    open = { openSection(it) }, openMix = { openSection(LibrarySection.Mixes, mix = it) },
                                    openAlbum = { openSection(LibrarySection.Albums, it) }) {
                                    offlineNotice()
                                    if (!accountState.offlineOnly &&
                                        (deviceQueueAvailable || deviceQueueCanPublish)) DeviceQueueResume(
                                        app, account, deviceQueuePaused, sendDeviceQueueCommand,
                                        canImport = deviceQueueAvailable, canPublish = deviceQueueCanPublish,
                                        share = QueueShareView(state.queueRevision, state.mediaId, state.currentIndex, state.title, state.queue.size),
                                    )
                                }
                            }
                            HomeDestination.Discover -> if (!accountState.offlineOnly) {
                                val page = communityPage.takeIf { it == CommunityPage.Requests } ?: CommunityPage.Discover
                                CommunityNavigation(page) { communityDraft = null; communityPage = it }
                                NativeCommunity(
                                    app, account, page, communityDraft,
                                    request = { draft -> communityDraft = draft; communityPage = CommunityPage.Requests },
                                    openAlbum = { openSection(LibrarySection.Albums, it) },
                                )
                            }
                            HomeDestination.Notifications -> if (!accountState.offlineOnly) NativeCommunity(
                                app, account, CommunityPage.Notifications, null, request = {},
                                openAlbum = { album ->
                                    openSection(LibrarySection.Albums, album)
                                    notificationAlbum = true
                                },
                            )
                            HomeDestination.Profile -> ServerGate(app, account) { ProfilePages(it) }
                            HomeDestination.Server -> ServerGate(app, account) { AdministrationPages(it) }
                            HomeDestination.Accounts -> AccountRows(
                                accountState, onSelectAccount, reconnect, onRenameAccount, onRemoveAccount, addAccount)
                            HomeDestination.Search -> LibrarySearch(
                                app, account, accountState, searchSession, state.canEditQueue,
                                onPlayTrack, onPlayCollection, onQueueTrack,
                            )
                            HomeDestination.Library, HomeDestination.Collection, HomeDestination.Podcasts -> {
                                if (inCollection) PageFrame(section.label, stringResource(R.string.nav_collection)) {
                                    openSection(LibrarySection.Playlists)
                                }
                                // An open record, artist or mix is a page of its own, without the tabs over it.
                                val tabs: @Composable () -> Unit = {
                                    if (destination == HomeDestination.Library && page?.back == null) LibraryTabs(section, !accountState.busy) {
                                        notificationAlbum = false
                                        openSection(it)
                                    }
                                }
                                if (selectedAlbum == null || section != LibrarySection.Albums) tabs()
                                when (section) {
                                    LibrarySection.Podcasts -> key(account, accountState.offlineOnly) {
                                        NativePodcastBrowser(app, account, state.canEditQueue, onPlayEpisode)
                                    }
                                    LibrarySection.Mixes -> key(account) {
                                        SmartLibrary(app, account, accountState.offlineOnly, state.canEditQueue, onPlayCollection, onQueueTrack, selectedMix) { selectedMix = it }
                                    }
                                    LibrarySection.History -> key(account, accountState.offlineOnly) {
                                        ListeningHistory(app, account, accountState.offlineOnly, state.canEditQueue,
                                            onPlayTrack, onPlayCollection)
                                    }
                                    LibrarySection.Downloads -> key(account) { DownloadsLibrary(app, account, accountState.offlineOnly, onPlayCollection) }
                                    LibrarySection.Albums, LibrarySection.Artists, LibrarySection.Songs -> if (accountState.offlineOnly) {
                                        DownloadedBrowser(app, account, section, "", state.canEditQueue, onPlayCollection, onQueueTrack)
                                    } else {
                                        if (page?.back == null) LibraryPicker(accountState, onSelectLibrary)
                                        if (accountState.libraryLoadFailed) {
                                            TextButton(
                                                onClick = onRefresh,
                                                enabled = !accountState.busy,
                                            ) { Text(uiText(R.string.ui_browse_retry_load)) }
                                        }
                                        when (section) {
                                            LibrarySection.Albums -> key(accountState.libraryRevision) {
                                                val backLabel = if (notificationAlbum) stringResource(R.string.community_back_notifications)
                                                    else stringResource(R.string.browse_back_albums)
                                                AlbumBrowser(app, account, accountState.selectedLibraryId, state.canEditQueue,
                                                    onPlayCollection, onQueueTrack, selectedAlbum, backLabel) { entry ->
                                                    selectedAlbum = entry
                                                    if (entry == null && notificationAlbum) {
                                                        notificationAlbum = false
                                                        destination = HomeDestination.Notifications
                                                    }
                                                }
                                            }
                                            LibrarySection.Artists -> key(selectedArtist?.id) {
                                                val fromFavorite = selectedArtist
                                                ArtistBrowser(app, account, accountState.selectedLibraryId,
                                                    state.canEditQueue, onPlayCollection, onQueueTrack, accountState.libraryRevision,
                                                    initialArtist = fromFavorite, exitLabel = uiText(R.string.ui_browse_back_favorites),
                                                    onExit = if (fromFavorite != null) ({ openSection(LibrarySection.Favorites) }) else null)
                                            }
                                            else -> {
                                                val libraryId = accountState.selectedLibraryId
                                                if (libraryId != null) key(account, libraryId, accountState.libraryRevision) {
                                                    NativeSongs(app, account, libraryId, state.canEditQueue, onPlayTrack, onQueueTrack)
                                                } else Text(stringResource(R.string.browse_select_library))
                                            }
                                        }
                                    }
                                    LibrarySection.Favorites -> {
                                        val revision by app.favoriteRevision.collectAsState()
                                        val storage by app.downloads.storageRevision.collectAsState()
                                        val view = if (accountState.offlineOnly) FavoriteView.Tracks else favoriteView
                                        if (!accountState.offlineOnly) FavoriteViewPicker(view) { favoriteView = it }
                                        if (view == FavoriteView.Tracks) {
                                            key(account, revision, accountState.offlineOnly, if (accountState.offlineOnly) storage else 0) {
                                                PagedCatalog(
                                                    load = { app.favoritePage(account, it, 100u) },
                                                    emptyMessage = if (accountState.offlineOnly) uiText(R.string.ui_browse_no_saved_favorites)
                                                        else uiText(R.string.ui_browse_track_favorite_hint),
                                                ) { tracks, more ->
                                                    FavoritesLibrary(app, account, tracks, more, state.canEditQueue,
                                                        onPlayCollection, onPlayTrack, onQueueTrack)
                                                }
                                            }
                                        } else FavoriteCollectionsList(app, account, view) { item ->
                                            if (view == FavoriteView.Albums) openSection(LibrarySection.Albums, item)
                                            else {
                                                openSection(LibrarySection.Artists)
                                                selectedArtist = item
                                            }
                                        }
                                    }
                                    LibrarySection.Playlists -> PlaylistLibrary(app, account, accountState.offlineOnly,
                                        state.canEditQueue, onPlayCollection, onQueueTrack) { openSection(it) }
                                }
                            }
                        }
                    } else if (account == null && !showConnection) {
                        SectionHeading(uiText(R.string.ui_browse_saved_accounts))
                        AccountRows(accountState, onSelectAccount, reconnect, onRenameAccount, onRemoveAccount, addAccount)
                    }
                    if (accountState.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                    }
                    accountState.message?.let { message ->
                        if (message.isNotBlank()) Notice(message)
                    }
                    if (!keyboard) Spacer(Modifier.height(with(density) { dockHeight.toDp() }))
                }
                if (overCover) header()
                }
            }
            if (!keyboard && (shell != null || state.hasItem || state.canResume)) Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, dockFade())))
                    .onSizeChanged { dockHeight = it.height }.navigationBarsPadding().padding(top = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                state.error?.takeIf { !showPlayer }?.let {
                    Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.error)
                }
                Dock(
                    destination, accountState.offlineOnly, sections = shell != null,
                    player = if (state.hasItem || state.canResume) ({
                        MiniPlayer(state, picture, { showPlayer = true }, onPlayPause, onPrevious, onNext)
                    }) else null,
                ) {
                    if (it == HomeDestination.Home) {
                        communityPage = null
                        communityDraft = null
                        notificationAlbum = false
                    }
                    // Pressing the open section again goes back to its first page.
                    if (it == destination && it == HomeDestination.Collection) openSection(LibrarySection.Playlists)
                    if (it == destination && it == HomeDestination.Library) openSection(section)
                    destination = it
                }
            }
            // The player leaves the system bars see-through: they show its colour, not the page under it.
            if (showPlayer) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).libraryLight())
            } }
        }
        accountState.account?.let { account ->
            if (showAccountMenu) AccountSheet(
                account, accountState.offlineOnly,
                profile = { showAccountMenu = false; destination = HomeDestination.Profile },
                server = if (accountState.offlineOnly || !remember(account) { app.administers(account) }) null
                    else ({ showAccountMenu = false; destination = HomeDestination.Server }),
                notifications = { showAccountMenu = false; destination = HomeDestination.Notifications },
                settings = { showAccountMenu = false; settingsOpen = true },
                servers = { showAccountMenu = false; destination = HomeDestination.Accounts },
                sync = if (accountState.offlineOnly || accountState.selectedLibraryId == null) null
                    else ({ showAccountMenu = false; onRefresh() }),
                close = { showAccountMenu = false },
            )
            if (settingsOpen) AppSettings(app, account) { settingsOpen = false }
        }
        if (showPlayer) {
            NowPlayingDialog(
                state, app, accountState.account, picture, { showPlayer = false }, onPrevious, onPlayPause, onNext,
                onSeek, onSpeed, onQueueAction, onRepeat, onShuffle,
            )
        }
    } }
}
