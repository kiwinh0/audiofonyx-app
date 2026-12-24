package org.audiofonyx.app

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.audiofonyx.app.playback.readBoundedArtwork
import org.audiofonyx.app.playback.AudiofonyxStreamDataSource
import org.audiofonyx.app.playback.NativeStreamRequest
import org.audiofonyx.app.playback.CarArtwork
import org.audiofonyx.app.playback.CarArtKind
import org.audiofonyx.app.playback.DownloadFiles
import org.audiofonyx.app.playback.FavoriteSnapshots
import org.audiofonyx.app.playback.SmartLists
import org.audiofonyx.app.playback.makeSmartLists
import org.audiofonyx.app.playback.PlaybackSettings
import org.audiofonyx.app.playback.StreamingQuality
import org.audiofonyx.app.playback.DownloadSettings
import org.audiofonyx.app.playback.DownloadQuality
import org.audiofonyx.app.playback.DownloadQualityUnavailable
import org.audiofonyx.app.playback.DownloadNetwork
import org.audiofonyx.app.playback.DownloadNetworkChanged
import org.audiofonyx.app.playback.ListeningEntry
import org.audiofonyx.app.playback.LocalListening
import org.audiofonyx.app.playback.ListenOutbox
import org.audiofonyx.app.playback.PendingListen
import org.audiofonyx.app.playback.OfflineDownloads
import org.audiofonyx.app.playback.copyAudio
import org.audiofonyx.app.playback.isTrackMediaId
import org.audiofonyx.app.playback.networkChanges
import org.audiofonyx.app.playback.owns
import org.audiofonyx.app.playback.trackIdFromMediaId
import org.audiofonyx.app.playback.trackMediaId
import org.audiofonyx.app.playback.voiceResults
import org.audiofonyx.app.playback.PreparedStreamRegistry
import org.audiofonyx.app.playback.PlaybackResumeStore
import org.audiofonyx.app.playback.SavedPlayback
import org.audiofonyx.app.playback.SharedPlayerRegistry
import org.audiofonyx.app.security.AndroidCredentialStore
import org.audiofonyx.app.security.SecretBytes
import org.audiofonyx.core.AudiofonyxCore
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiAudiofonyxCatalog
import org.audiofonyx.core.FfiMusicPlaylist
import org.audiofonyx.core.FfiPlaylistCreation
import org.audiofonyx.core.FfiPlaylistPermissions
import org.audiofonyx.core.FfiProvider
import org.audiofonyx.core.FfiPlaylistEntries
import org.audiofonyx.core.FfiPlaylistEntry
import org.audiofonyx.core.FfiMusicEntry
import org.audiofonyx.core.FfiDiscographyPage
import org.audiofonyx.core.FfiMusicCollection
import org.audiofonyx.core.FfiStreamRequest
import org.audiofonyx.core.FfiTrack
import org.audiofonyx.core.FfiTrackPage
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

data class SavedAudioAccount(
    val provider: String,
    val serverId: String,
    val accountId: String,
    val displayName: String,
    val endpoint: String,
    val userId: String = "",
    val username: String,
    val credentialReference: String,
    val deviceId: String = "",
    val remoteServerId: String = "",
)

internal class PlaylistChanged : Exception()

internal class AccountIdentityMismatch : Exception()

internal class ServerIdentityMismatch : Exception()

internal class UnverifiedServerAlias : Exception()

internal class DuplicateServerAlias : Exception()

internal class PrivateNetworkConsentRequired(val endpoint: String, val network: Network?) : Exception()

private class OfflineMediaUnavailable : Exception()

internal data class AudioConnectionState(
    val account: SavedAudioAccount? = null,
    val availableAccounts: List<SavedAudioAccount> = emptyList(),
    val libraries: List<Pair<String, String>> = emptyList(),
    val tracks: List<FfiTrack> = emptyList(),
    val selectedLibraryId: String? = null,
    val libraryLoadFailed: Boolean = false,
    val libraryRevision: Int = 0,
    val refreshRevision: Long = 0,
    val offlineOnly: Boolean = false,
    val message: String? = null,
    val busy: Boolean = false,
    /** The last sign-in stopped to ask for a two-step code. */
    val needsCode: Boolean = false,
)

internal val SavedAudioAccount.isAudioFonyx: Boolean get() = provider == "audiofonyx"

/** Owns the active Rust provider handle and bridges securely stored accounts to Media3. */
class AudiofonyxApplication : Application() {
    val core: AudiofonyxCore by lazy { AudiofonyxCore() }
    private val credentials by lazy { AndroidCredentialStore(this) }
    private val activeAudiofonyxCatalog = AtomicReference<FfiAudiofonyxCatalog?>(null)
    private val operationLock = Mutex()
    internal val playbackResume by lazy { PlaybackResumeStore(this) }
    internal val carArtwork by lazy { CarArtwork(this) }
    private val favoriteSnapshots by lazy { FavoriteSnapshots(this) }
    internal val localListening by lazy { LocalListening(this) }
    private val listenOutbox by lazy { ListenOutbox(this) }
    private val listenSync = Mutex()
    private val listenScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val openSession = MutableStateFlow<ServerSession?>(null)

    /** Open only after the password, for the account and administration pages. Never saved. */
    internal val serverSession: StateFlow<ServerSession?> = openSession

    internal suspend fun openServerSession(account: SavedAudioAccount, password: String, code: String) {
        requirePrivateConsent(account.endpoint)
        val secret = password.toByteArray(Charsets.UTF_8)
        val link = try {
            core.openAccountSession(account.endpoint, account.username, secret, code, account.userId)
        } finally {
            secret.fill(0)
        }
        val session = ServerSession(account, link) { lost -> openSession.compareAndSet(lost, null) }
        if (state().account != account) {
            session.end()
            throw CancellationException()
        }
        openSession.getAndUpdate { session }?.let { previous -> listenScope.launch { runCatching { previous.end() } } }
    }

    internal fun closeServerSession(session: ServerSession? = openSession.value) {
        if (session != null && openSession.compareAndSet(session, null)) listenScope.launch { runCatching { session.end() } }
    }

    /** Whether the open account administers the server. The server decides again on every request. */
    internal fun administers(account: SavedAudioAccount): Boolean =
        runCatching { audioFonyxCatalog(account).identity().role == "admin" }.getOrDefault(false)
    private val episodeSync = Mutex()

    /** Finishes an account change even if the screen that asked for it is recreated. */
    internal suspend fun <T> detached(work: suspend AudiofonyxApplication.() -> T): T =
        listenScope.async { work() }.await()

    override fun onCreate() {
        super.onCreate()
        AppUiText.initialize(this)
        listenScope.launch {
            while (isActive) {
                delay(30_000)
                state().account?.let { account ->
                    flushListens(account)
                    syncEpisodeProgress(account)
                }
            }
        }
        listenScope.launch {
            connection.map { it.offlineOnly }.distinctUntilChanged().collectLatest { offline ->
                if (offline) reconnectWhenPossible()
            }
        }
    }

    private suspend fun reconnectWhenPossible() {
        val connectivity = getSystemService(ConnectivityManager::class.java) ?: return
        connectivity.networkChanges().map { activeNetwork() }.distinctUntilChanged().collectLatest { network ->
            if (network == null) return@collectLatest
            for (wait in generateSequence(RECONNECT_FIRST_MS) { minOf(it * 5, RECONNECT_LONGEST_MS) }) {
                delay(wait)
                try {
                    if (!reconnectSavedAccount(force = true).offlineOnly) return@collectLatest
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: PrivateNetworkConsentRequired) {
                    // Only the user can continue; asking again would not change that.
                    return@collectLatest
                } catch (_: Exception) {
                    if (!state().offlineOnly) return@collectLatest
                }
            }
        }
    }
    internal val downloadedIndex = DownloadedIndex(this)
    internal val downloadFiles by lazy { DownloadFiles(this) }
    internal val appearance by lazy { AppPreferences(this) }
    internal val playbackSettings by lazy { PlaybackSettings(this) }
    internal val downloadSettings by lazy { DownloadSettings(this) }
    internal val downloads by lazy {
        OfflineDownloads(downloadFiles, downloadSettings, { state().account == it && !state().offlineOnly }, ::downloadTrack,
            onActive = { DownloadService.start(this) }, onFailure = ::checkCredential)
    }
    private val preferences by lazy { getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE) }
    private fun albumViewKey(account: SavedAudioAccount) =
        "albumList:${account.provider}:${account.serverId}:${account.accountId}"

    private fun homeKey(account: SavedAudioAccount) = "homeLayout:${albumViewKey(account)}"

    internal fun homeLayout(account: SavedAudioAccount) =
        HomeBlock.read(preferences.getString(homeKey(account), null))

    internal fun saveHomeLayout(account: SavedAudioAccount, layout: List<HomeBlock>) {
        preferences.edit().putString(homeKey(account), HomeBlock.write(layout)).apply()
    }

    internal fun prefersAlbumList(account: SavedAudioAccount) =
        preferences.getBoolean(albumViewKey(account), false)

    internal fun setAlbumList(account: SavedAudioAccount, enabled: Boolean) {
        preferences.edit().putBoolean(albumViewKey(account), enabled).apply()
    }

    private val tracksByMediaId = ConcurrentHashMap<String, FfiTrack>()
    private val stateRef = MutableStateFlow(AudioConnectionState())
    internal val connection = stateRef.asStateFlow()

    internal fun lastSavedAccount(): SavedAudioAccount? = preferredAccount(readAccounts())

    private fun preferredAccount(accounts: List<SavedAudioAccount>): SavedAudioAccount? {
        val preferred = preferences.getString(ACTIVE_ACCOUNT_KEY, null)
        return accounts.firstOrNull { it.accountId == preferred } ?: accounts.lastOrNull()
    }

    internal fun state(): AudioConnectionState = stateRef.value

    private fun publishConnection(state: AudioConnectionState) {
        val previous = stateRef.value
        if (state.account != previous.account || state.selectedLibraryId != previous.selectedLibraryId ||
            state.libraryRevision != previous.libraryRevision || state.offlineOnly != previous.offlineOnly
        ) favoriteSnapshots.resetScan()
        if (state.account != previous.account) {
            source.value = null
            downloadedIndex.clear()
            closeServerSession()
        }
        stateRef.value = state
        if (!state.offlineOnly && (previous.offlineOnly || previous.account != state.account)) {
            state.account?.let { account ->
                    listenScope.launch { flushListens(account) }
                    episodeProgressChanged(account)
                }
            resumeDownloads()
        }
    }

    private val credentialCheck = Mutex()

    /**
     * A token can be revoked or expire while its account stays open, and then every
     * screen fails in its own way. Asks the server once and says what really happened.
     */
    internal fun checkCredential() {
        listenScope.launch {
            if (!credentialCheck.tryLock()) return@launch
            try {
                val account = state().account ?: return@launch
                if (state().offlineOnly || !hasPlaybackNetwork() || !hasPrivateConsent(account.endpoint)) return@launch
                audioFonyxCatalog(account).artists(0u, 1u)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: CoreException.InvalidCredentialInput) {
                operationLock.withLock {
                    val message = uiText(R.string.ui_browse_token_rejected)
                    if (state().account != null && state().message != message) {
                        publishConnection(state().copy(message = message))
                    }
                }
            } catch (_: Exception) {
                // Anything else is not about the token.
            } finally {
                credentialCheck.unlock()
            }
        }
    }

    internal fun resumeDownloads() {
        val current = state()
        val account = current.account ?: return
        if (current.offlineOnly || !hasPrivateConsent(account.endpoint)) return
        listenScope.launch { runCatching { downloads.resumeInterrupted(account) } }
    }

    suspend fun ensureConnected() {
        if (state().account == null) reconnectSavedAccount()
    }

    internal suspend fun probeAudioFonyx(endpoint: String): String =
        core.discoverAudiofonyx(core.validateServerEndpoint(endpoint)).name

    // Plain HTTP trust is explicit and lasts only for this process and Android
    // network. Never reuse persisted tokens automatically on another network.
    private val privateNetworkConsent = ConcurrentHashMap<String, Network>()

    private fun activeNetwork(): Network? =
        getSystemService(ConnectivityManager::class.java)?.activeNetwork

    private val consentRequests = MutableStateFlow<PrivateNetworkConsentRequired?>(null)
    /** Set when the open account needs the user to trust the current network again. */
    internal val consentRequest = consentRequests.asStateFlow()
    @Volatile private var declinedConsent: Pair<String, Network>? = null

    /** After a refusal, covers and lists that keep failing must not ask again until the app is reopened. */
    internal fun closeConsentRequest(declined: Pair<String, Network>?) {
        declinedConsent = declined
        consentRequests.value = null
    }
    internal fun allowConsentRequest() { declinedConsent = null }

    private fun hasPrivateConsent(endpoint: String): Boolean =
        !endpoint.startsWith("http://") || activeNetwork()?.let { it == privateNetworkConsent[endpoint] } == true

    private fun requirePrivateConsent(endpoint: String): Network? {
        if (!endpoint.startsWith("http://")) return null
        val network = activeNetwork()
        if (network == null || privateNetworkConsent[endpoint] != network) {
            privateNetworkConsent.remove(endpoint)
            val required = PrivateNetworkConsentRequired(endpoint, network)
            if (network != null && state().account?.endpoint == endpoint && declinedConsent != endpoint to network) {
                consentRequests.value = required
            }
            throw required
        }
        return network
    }

    /** A stream opened on the previous network fails without saying why. */
    internal fun askForConsentIfMissing() {
        state().takeUnless { it.offlineOnly }?.account?.let { runCatching { requirePrivateConsent(it.endpoint) } }
    }

    /** Whether a media button can lead to playback without opening the app. */
    internal fun canStartPlayback(): Boolean {
        val current = state()
        val account = current.account ?: lastSavedAccount() ?: return false
        val offline = current.offlineOnly || !hasPlaybackNetwork()
        if (!offline && !hasPrivateConsent(account.endpoint)) {
            // Without an open account the server has to be asked first, and that needs consent.
            return current.account != null && savedPlayback(account, downloadedOnly = true) != null
        }
        if (savedPlayback(account, downloadedOnly = offline) != null) return true
        return offline && playbackResume.load(account) == null && downloadFiles.hasTracks(account)
    }

    /** The cause, when it is one the person can do something about. */
    internal fun failureCause(error: Throwable): String? = when (error) {
        is PrivateNetworkConsentRequired -> uiText(R.string.ui_browse_private_confirm_again)
        is CoreException.ServerUnreachable -> uiText(R.string.connect_unreachable)
        is CoreException.InvalidCredentialInput -> uiText(R.string.ui_browse_token_rejected)
        else -> null
    }

    private fun openAccountMessage(error: Exception): String = when (error) {
        is PrivateNetworkConsentRequired -> uiText(R.string.ui_browse_private_confirm_again)
        is OfflineMediaUnavailable, is CoreException.ServerUnreachable ->
            uiText(R.string.ui_browse_server_unreachable_no_downloads)
        is CoreException.InvalidCredentialInput -> uiText(R.string.ui_browse_token_rejected)
        is CoreException.WrongAccountScope -> uiText(R.string.ui_browse_server_identity_changed)
        else -> uiText(R.string.ui_browse_open_account_failed)
    }

    internal suspend fun signInAudioFonyx(
        address: String, alias: String, secret: SignInSecret, saved: SavedAudioAccount? = null, privateHttpConfirmed: Boolean = false,
        changeAddress: Boolean = false,
    ): AudioConnectionState = operationLock.withLock {
        withContext(Dispatchers.IO) {
            val endpoint = core.validateServerEndpoint(address)
            // Confirm the canonical address, not just the raw text in the UI.
            require(!endpoint.startsWith("http://") || privateHttpConfirmed)
            val accounts = readAccounts()
            val replacement = saved?.let { target ->
                accounts.firstOrNull { it.accountId == target.accountId && it.credentialReference == target.credentialReference }
                    ?: throw AccountIdentityMismatch()
            }
            if (changeAddress) {
                if (replacement == null || replacement.remoteServerId.isBlank()) throw UnverifiedServerAlias()
                require(replacement.endpoint != endpoint)
            } else {
                require(replacement == null || replacement.endpoint == endpoint)
            }
            val privateNetwork = if (endpoint.startsWith("http://")) checkNotNull(activeNetwork()) else null
            val server = core.discoverAudiofonyx(endpoint)
            if (privateNetwork != null) check(activeNetwork() == privateNetwork)
            val token = when (secret) {
                is SignInSecret.Token -> secret.value.trim().toByteArray(Charsets.UTF_8)
                is SignInSecret.Password -> {
                    val password = secret.password.toByteArray(Charsets.UTF_8)
                    try {
                        core.issueAudiofonyxToken(endpoint, secret.username, password, secret.code,
                            "AudioFonyx Android · ${android.os.Build.MODEL}")
                    } finally {
                        password.fill(0)
                    }
                }
            }
            val reference = UUID.randomUUID().toString()
            var selectionChanged = false
            var catalog: FfiAudiofonyxCatalog? = null
            var persisted = false
            try {
                val identity = core.identifyAudiofonyx(endpoint, token)
                if (replacement != null && identity.id != replacement.userId) throw AccountIdentityMismatch()
                val atEndpoint = accounts.firstOrNull { it.endpoint == endpoint && it.userId == identity.id }
                if (changeAddress && atEndpoint != null && atEndpoint.accountId != replacement?.accountId) {
                    throw DuplicateServerAlias()
                }
                val previous = replacement ?: atEndpoint
                val expectedInstance = previous?.remoteServerId?.takeIf(String::isNotBlank)
                if (expectedInstance != null && identity.instanceId != expectedInstance) {
                    throw ServerIdentityMismatch()
                }
                val derivedServerId = "audiofonyx:" + UUID.nameUUIDFromBytes(endpoint.toByteArray(Charsets.UTF_8))
                val serverId = previous?.serverId ?: if (accounts.any { it.serverId == derivedServerId && it.endpoint != endpoint }) {
                    "audiofonyx:" + UUID.randomUUID()
                } else derivedServerId
                val accountId = previous?.accountId
                    ?: UUID.nameUUIDFromBytes("$serverId:${identity.id}".toByteArray(Charsets.UTF_8)).toString()
                val account = SavedAudioAccount(
                    PROVIDER_AUDIOFONYX, serverId, accountId,
                    alias.trim().ifBlank { previous?.displayName ?: server.name.ifBlank { endpoint.toUri().host ?: endpoint } },
                    endpoint, identity.id, identity.username, reference, previous?.deviceId.orEmpty(),
                    identity.instanceId.orEmpty(),
                )
                state().account?.let { downloads.cancelAccount(it) }
                SharedPlayerRegistry.clearQueue()
                publishConnection(AudioConnectionState(availableAccounts = readAccounts(), message = uiText(R.string.ui_browse_switching_account), busy = true))
                selectionChanged = true
                clearCatalogs()
                core.activateAccount(serverId, accountId)
                if (privateNetwork != null) check(activeNetwork() == privateNetwork)
                val connected = core.connectAudiofonyx(endpoint, token, serverId, accountId, identity.id, identity.instanceId)
                catalog = connected
                if (privateNetwork != null) check(activeNetwork() == privateNetwork)
                val tracks = connected.tracks(0u, 60u)
                if (privateNetwork != null) check(activeNetwork() == privateNetwork)
                check(tracks.all(account::owns))
                credentials.store(reference, token)
                saveAccount(account)
                if (privateNetwork != null) privateNetworkConsent[endpoint] = privateNetwork
                persisted = true
                activeAudiofonyxCatalog.set(connected)
                catalog = null
                retryCredentialCleanup()
                publishAudioFonyxLibrary(account, tracks)
            } catch (failure: Exception) {
                if (!persisted) runCatching { credentials.delete(reference) }
                if (selectionChanged) {
                    clearCatalogs()
                    publishConnection(AudioConnectionState(availableAccounts = readAccounts()))
                }
                throw failure
            } finally {
                catalog?.close()
                token.fill(0)
            }
        }
    }

    private fun publishAudioFonyxLibrary(account: SavedAudioAccount, tracks: List<FfiTrack>): AudioConnectionState {
        check(tracks.all(account::owns))
        tracks.forEach(::mediaIdFor)
        return AudioConnectionState(
            account = account, availableAccounts = readAccounts(), tracks = tracks,
            libraries = listOf(AUDIOFONYX_LIBRARY_ID to uiText(R.string.ui_browse_all_music)),
            selectedLibraryId = AUDIOFONYX_LIBRARY_ID, libraryRevision = state().libraryRevision + 1,
            message = libraryMessage(tracks),
        ).also(::publishConnection)
    }

    private fun audioFonyxCatalog(account: SavedAudioAccount): FfiAudiofonyxCatalog {
        check(account.isAudioFonyx && state().account == account && !state().offlineOnly)
        requirePrivateConsent(account.endpoint)
        return checkNotNull(activeAudiofonyxCatalog.get())
    }

    internal suspend fun reconnectSavedAccount(force: Boolean = false): AudioConnectionState = operationLock.withLock {
        withContext(Dispatchers.IO) {
            retryCredentialCleanup()
            val active = state()
            if (active.account != null && (!force || !active.offlineOnly)) return@withContext active
            val accounts = readAccounts()
            val account = active.account ?: preferredAccount(accounts)
                ?: return@withContext AudioConnectionState(availableAccounts = accounts, message = uiText(R.string.ui_browse_connect_server_hint))
                    .also(::publishConnection)
            if (!hasPlaybackNetwork()) {
                if (active.offlineOnly) return@withContext active
                val next = offlineState(account, accounts) ?: AudioConnectionState(
                    availableAccounts = accounts,
                    message = openAccountMessage(OfflineMediaUnavailable()),
                )
                publishConnection(next)
                return@withContext next
            }
            val secret: SecretBytes = credentials.retrieve(account.credentialReference) ?: run {
                SharedPlayerRegistry.clearQueue()
                clearCatalogs()
                return@withContext AudioConnectionState(
                    availableAccounts = accounts,
                    message = uiText(R.string.ui_browse_secure_credential_missing),
                ).also(::publishConnection)
            }
            val token = secret.copy()
            try {
                core.activateAccount(account.serverId, account.accountId)
                openSavedCatalog(account, token)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // A failed attempt changes nothing for whoever is listening to downloads,
                // unless the server says that this account is no longer theirs.
                if (active.offlineOnly && error !is CoreException.InvalidCredentialInput &&
                    error !is CoreException.WrongAccountScope) {
                    if (error is CoreException.ServerUnreachable) return@withContext active
                    throw error
                }
                SharedPlayerRegistry.clearQueue()
                clearCatalogs()
                if (error is CoreException.ServerUnreachable) {
                    offlineState(account, accounts)?.let {
                        publishConnection(it)
                        return@withContext it
                    }
                }
                publishConnection(AudioConnectionState(availableAccounts = accounts, message = openAccountMessage(error)))
                throw error
            } finally {
                token.fill(0)
                secret.close()
            }
        }
    }

    internal fun hasPlaybackNetwork(): Boolean = activeNetwork() != null

    internal fun savedPlayback(account: SavedAudioAccount, downloadedOnly: Boolean = state().offlineOnly): SavedPlayback? =
        playbackResume.load(account)?.let { saved ->
            if (downloadedOnly || !hasPlaybackNetwork()) saved.downloadedOnly { downloadFiles.audio(account, it) != null }
            else saved
        }

    private fun offlineState(account: SavedAudioAccount, accounts: List<SavedAudioAccount>): AudioConnectionState? =
        if (!downloadFiles.hasTracks(account)) null else AudioConnectionState(
            account = account, availableAccounts = accounts, offlineOnly = true,
            message = uiText(R.string.ui_browse_server_offline_downloads),
        )

    internal suspend fun selectSavedAccount(accountId: String, confirmedNetwork: Network? = null): AudioConnectionState = operationLock.withLock {
        withContext(Dispatchers.IO) {
            val account = readAccounts().firstOrNull { it.accountId == accountId }
                ?: error(uiText(R.string.ui_browse_saved_account_unavailable))
            val secret = credentials.retrieve(account.credentialReference)
                ?: error(uiText(R.string.ui_browse_secure_credential_missing))
            val token = secret.copy()
            try {
                state().account?.let { downloads.cancelAccount(it) }
                SharedPlayerRegistry.clearQueue()
                publishConnection(AudioConnectionState(availableAccounts = readAccounts(), message = uiText(R.string.ui_browse_switching_account), busy = true))
                activeAudiofonyxCatalog.getAndSet(null)?.close()
                PreparedStreamRegistry.clear()
                tracksByMediaId.clear()
                core.activateAccount(account.serverId, account.accountId)
                val nextState = if (!hasPlaybackNetwork()) {
                    offlineState(account, readAccounts())?.also(::publishConnection) ?: throw OfflineMediaUnavailable()
                } else try {
                    openSavedCatalog(account, token, confirmedNetwork)
                } catch (failure: CoreException.ServerUnreachable) {
                    offlineState(account, readAccounts())?.also(::publishConnection) ?: throw failure
                }
                check(preferences.edit().putString(ACTIVE_ACCOUNT_KEY, account.accountId).commit())
                nextState
            } catch (failure: Exception) {
                clearCatalogs()
                publishConnection(AudioConnectionState(availableAccounts = readAccounts(), message = openAccountMessage(failure)))
                throw failure
            } finally {
                token.fill(0)
                secret.close()
            }
        }
    }

    private suspend fun openSavedCatalog(
        account: SavedAudioAccount, token: ByteArray, confirmedNetwork: Network? = null,
    ): AudioConnectionState {
        val startingNetwork = activeNetwork()
        core.discoverAudiofonyx(account.endpoint)
        val network = if (account.endpoint.startsWith("http://") && confirmedNetwork != null) {
            val current = activeNetwork()
            if (confirmedNetwork != startingNetwork || confirmedNetwork != current) {
                throw PrivateNetworkConsentRequired(account.endpoint, current)
            }
            confirmedNetwork
        } else requirePrivateConsent(account.endpoint)
        val catalog = core.connectAudiofonyx(
            account.endpoint, token, account.serverId, account.accountId, account.userId,
            account.remoteServerId.ifBlank { null },
        )
        var verifiedAccount = account
        val tracks = try {
            if (network != null && activeNetwork() != network) {
                throw PrivateNetworkConsentRequired(account.endpoint, activeNetwork())
            }
            val result = catalog.tracks(0u, 60u)
            if (network != null && activeNetwork() != network) {
                throw PrivateNetworkConsentRequired(account.endpoint, activeNetwork())
            }
            val verifiedInstance = catalog.identity().instanceId
            if (account.remoteServerId.isBlank() && verifiedInstance != null) {
                verifiedAccount = account.copy(remoteServerId = verifiedInstance)
                saveAccount(verifiedAccount)
            }
            result
        } catch (failure: Exception) {
            catalog.close()
            throw failure
        }
        activeAudiofonyxCatalog.getAndSet(catalog)?.close()
        if (network != null) privateNetworkConsent[account.endpoint] = network
        return publishAudioFonyxLibrary(verifiedAccount, tracks)
    }

    suspend fun loadTracks(libraryId: String, start: UInt, limit: UInt): List<FfiTrack> =
        browseLibraryTracks(checkNotNull(state().account), libraryId, start, limit).first

    internal suspend fun selectLibrary(libraryId: String): AudioConnectionState {
        require(libraryId == AUDIOFONYX_LIBRARY_ID)
        return state()
    }

    internal suspend fun refreshLibrary(): AudioConnectionState = operationLock.withLock {
        val account = checkNotNull(state().account)
        withContext(Dispatchers.IO) {
            publishAudioFonyxLibrary(account, audioFonyxTracks(account, 0u, 60u))
        }
    }

    private fun <T> List<T>.pageWithNext(start: UInt, limit: UInt): Pair<List<T>, UInt?> {
        val rows = page(start, limit)
        return rows to (start + rows.size.toUInt()).takeIf { it < size.toUInt() }
    }

    private fun <T> List<T>.serverPage(start: UInt, pageSize: UInt): Pair<List<T>, UInt?> =
        this to (start + pageSize).takeIf { size.toUInt() == pageSize && it > start }

    internal suspend fun searchCollections(
        account: SavedAudioAccount, kind: FfiMusicCollection, term: String, start: UInt, limit: UInt,
    ): Pair<List<FfiMusicEntry>, UInt?> = withContext(Dispatchers.IO) {
        val catalog = audioFonyxCatalog(account)
        val size = limit.coerceIn(1u, 100u)
        val (entries, paginated) = when (kind) {
            FfiMusicCollection.ARTIST -> catalog.searchCollectionPage(term, start, size).let { page ->
                page.artists.map { FfiMusicEntry(it.id, it.name) } to page.paginated
            }
            FfiMusicCollection.ALBUM -> catalog.searchCollectionPage(term, start, size).let { page ->
                page.albums.map { FfiMusicEntry(it.id, it.title) } to page.paginated
            }
            FfiMusicCollection.PLAYLIST -> catalog.playlists().map { FfiMusicEntry(it.id, it.name) }
                .filter { it.name.contains(term, ignoreCase = true) }.pageWithNext(start, size).first to true
        }
        check(state().account == account)
        if (paginated) entries.serverPage(start, size) else entries to null
    }

    internal suspend fun searchTracks(
        account: SavedAudioAccount, term: String, start: UInt, limit: UInt,
    ): FfiTrackPage = withContext(Dispatchers.IO) {
        val connection = state()
        check(connection.account == account)
        val (tracks, next) = if (connection.offlineOnly) downloadedIndex.load(account).matchingSongs(term).pageWithNext(start, limit)
            else audioFonyxCatalog(account).searchPage(term, start, limit.coerceIn(1u, 100u)).let { it.tracks to it.next }
        check(state().account == account && state().offlineOnly == connection.offlineOnly && tracks.all(account::owns))
        FfiTrackPage(emptyList(), tracks.onEach(::mediaIdFor), next)
    }

    internal suspend fun discography(account: SavedAudioAccount, libraryId: String?, artistId: String): Pair<List<FfiTrack>, List<FfiMusicEntry>> {
        val result = mutableListOf<FfiTrack>()
        var offset = 0u
        do {
            val (tracks, next) = discographyPage(account, libraryId, artistId, offset, 100u)
            result += tracks
            if (next == null) break
            offset = next
        } while (result.size < MAX_VOICE_TRACKS)
        return result to emptyList()
    }

    internal suspend fun discographyPage(
        account: SavedAudioAccount, libraryId: String?, artistId: String, start: UInt, limit: UInt,
    ): FfiDiscographyPage {
        require(libraryId == null || libraryId == AUDIOFONYX_LIBRARY_ID)
        val bounded = limit.coerceIn(1u, 100u)
        val tracks = browseArtistTracks(account, artistId, start, bounded)
        return FfiDiscographyPage(tracks, tracks.serverPage(start, bounded).second, emptyList())
    }

    internal suspend fun voiceTracks(account: SavedAudioAccount, term: String, limit: Int): List<FfiTrack> =
        searchTracks(account, term, 0u, limit.coerceIn(1, 100).toUInt()).tracks.asSequence()
            .voiceResults(term, limit) { it.title }

    internal suspend fun voiceCollections(
        account: SavedAudioAccount, kind: FfiMusicCollection, term: String, limit: Int,
    ): List<FfiMusicEntry> {
        val rows = if (state().offlineOnly) when (kind) {
            FfiMusicCollection.ARTIST -> downloadedIndex.load(account).artists
            FfiMusicCollection.ALBUM -> downloadedIndex.load(account).albums
            FfiMusicCollection.PLAYLIST -> emptyList()
        } else searchCollections(account, kind, term, 0u, limit.coerceIn(1, 100).toUInt()).first
        check(state().account == account)
        return rows.asSequence().voiceResults(term, limit) { it.name }
    }

    internal suspend fun voiceCollectionTracks(
        account: SavedAudioAccount, kind: FfiMusicCollection, id: String, limit: UInt,
    ): List<FfiTrack> {
        check(state().account == account)
        return when (kind) {
            FfiMusicCollection.ARTIST -> browseArtistTracks(account, id, 0u, limit)
            FfiMusicCollection.ALBUM -> albumTracks(id, 0u, limit)
            FfiMusicCollection.PLAYLIST -> playlistTracks(id, 0u, limit)
        }.also { check(state().account == account && it.all(account::owns)) }
    }

    internal suspend fun favoritePage(
        account: SavedAudioAccount, start: UInt, limit: UInt,
    ): Pair<List<FfiTrack>, UInt?> = withContext(Dispatchers.IO) {
        val connection = state()
        val revision = favoriteRevision.value
        check(connection.account == account)
        val local = connection.offlineOnly || !hasPlaybackNetwork()
        val rows = if (local) favoriteSnapshots.downloaded(account, downloadedIndex.load(account).music)
            else audioFonyxCatalog(account).favoriteTracks()
        operationLock.withLock {
            check(state().account == account && state().offlineOnly == connection.offlineOnly &&
                state().libraryRevision == connection.libraryRevision && revision == favoriteRevision.value)
            check(rows.all(account::owns))
            if (!local && start == 0u) favoriteSnapshots.save(account, rows.take(SMART_FAVORITE_LIMIT))
            val (tracks, next) = rows.pageWithNext(start, limit)
            tracks.onEach(::mediaIdFor) to next
        }
    }

    suspend fun playlists(start: UInt, limit: UInt): List<FfiMusicPlaylist> =
        browsePlaylists(checkNotNull(state().account)).page(start, limit)

    suspend fun playlistTracks(playlistId: String, start: UInt, limit: UInt): List<FfiTrack> =
        playlistEntries(checkNotNull(state().account), playlistId, start, limit).entries.map { it.track }

    private val directoryChanges = MutableStateFlow(0)
    internal val directoryRevision = directoryChanges.asStateFlow()

    internal suspend fun nativeDiscover(account: SavedAudioAccount, limit: UInt) =
        scopedCatalogBrowse(account) { it.discover(limit) }

    internal suspend fun nativeCatalogSearch(account: SavedAudioAccount, query: String, limit: UInt) =
        scopedCatalogBrowse(account) { it.searchCatalog(query, limit) }

    internal suspend fun nativeMusicRequests(account: SavedAudioAccount, limit: UInt) =
        scopedCatalogBrowse(account) { it.musicRequests(limit) }

    internal suspend fun nativeCreateMusicRequest(account: SavedAudioAccount, draft: MusicRequestDraft) =
        scopedCatalogBrowse(account) { it.createMusicRequest(draft.title, draft.artist, draft.album, draft.duration) }

    internal val queueDeviceId by lazy {
        val key = "queueDeviceIdV1"
        preferences.getString(key, null) ?: ("android-" + UUID.randomUUID()).also {
            check(preferences.edit().putString(key, it).commit())
        }
    }

    internal suspend fun deviceQueuesFor(account: SavedAudioAccount) =
        audioFonyxCatalog(account).playbackDevices().let { result ->
            check(state().account == account)
            if (account.remoteServerId.isBlank() || !result.instanceGuarded) result.copy(devices = emptyList(), copySupported = false)
            else result.copy(devices = result.devices.filterNot { it.deviceId == queueDeviceId })
        }

    internal suspend fun deviceQueueFor(account: SavedAudioAccount, deviceId: String) =
        audioFonyxCatalog(account).deviceQueue(deviceId).also { check(state().account == account) }

    internal suspend fun deviceQueueTrack(account: SavedAudioAccount, id: String) =
        audioFonyxCatalog(account).trackById(id).also { check(state().account == account && account.owns(it)) }

    internal suspend fun copyDeviceQueue(
        account: SavedAudioAccount, source: String, sourceRevision: Long, destinationRevision: Long,
    ) = audioFonyxCatalog(account).copyDeviceQueue(source, sourceRevision, queueDeviceId,
        destinationRevision, account.remoteServerId.also { check(it.isNotBlank()) })
        .also { check(state().account == account && account.remoteServerId.isNotBlank()) }

    internal suspend fun publishDeviceQueue(
        account: SavedAudioAccount, expectedRevision: Long, tracks: List<FfiTrack>,
        index: Int, positionMs: Long,
    ): org.audiofonyx.core.FfiAudiofonyxQueuePublishResult {
        check(index in tracks.indices && tracks.all(account::owns))
        val instance = account.remoteServerId.also { check(it.isNotBlank()) }
        return audioFonyxCatalog(account).publishDeviceQueue(
            queueDeviceId, expectedRevision, instance, tracks.map { it.id },
            tracks[index].id, index.toUInt(), positionMs.toULong(),
        ).also { check(state().account == account) }
    }

    internal suspend fun nativeNotifications(account: SavedAudioAccount, before: Long?, limit: UInt) =
        scopedCatalogBrowse(account) { it.notifications(before, limit) }

    internal suspend fun nativeReadNotification(account: SavedAudioAccount, id: Long) =
        scopedCatalogBrowse(account) { it.markNotificationRead(id) }

    internal suspend fun nativeMusicFacets(account: SavedAudioAccount) =
        scopedCatalogBrowse(account) { it.libraryFacets() }

    internal suspend fun nativeAlbumDetail(account: SavedAudioAccount, id: String) =
        scopedCatalogBrowse(account) { it.album(id) }.also { detail ->
            check(detail.tracks.all(account::owns))
            detail.tracks.forEach(::mediaIdFor)
        }

    internal suspend fun nativeAlbumPage(
        account: SavedAudioAccount, start: UInt, limit: UInt,
        filter: NativeMusicFilter = NativeMusicFilter(), artistId: String? = null,
    ) = scopedCatalogBrowse(account) { catalog ->
        val size = limit.coerceIn(1u, 100u)
        val rows = if (filter.isDefault) catalog.albums(start, size, artistId)
            else catalog.filteredAlbums(start, size, filter.genre, filter.year, filter.order)
        rows.serverPage(start, size)
    }

    private suspend fun <T> scopedCatalogBrowse(account: SavedAudioAccount, fetch: suspend (FfiAudiofonyxCatalog) -> T): T =
        withContext(Dispatchers.IO) {
            val catalog = audioFonyxCatalog(account)
            val response = fetch(catalog)
            check(state().account == account && !state().offlineOnly && activeAudiofonyxCatalog.get() === catalog)
            requirePrivateConsent(account.endpoint)
            response
        }

    internal suspend fun browseAlbumPage(
        account: SavedAudioAccount, libraryId: String?, start: UInt, limit: UInt, filter: String? = null,
    ): Pair<List<FfiMusicEntry>, UInt?> {
        require(libraryId == null || libraryId == AUDIOFONYX_LIBRARY_ID)
        if (!filter.isNullOrBlank()) return searchCollections(account, FfiMusicCollection.ALBUM, filter, start, limit)
        val (albums, next) = nativeAlbumPage(account, start, limit)
        return albums.map { FfiMusicEntry(it.id, it.title) } to next
    }

    private suspend fun audioFonyxTracks(account: SavedAudioAccount, start: UInt, limit: UInt): List<FfiTrack> {
        val catalog = audioFonyxCatalog(account)
        val tracks = catalog.tracks(start, limit.coerceIn(1u, 100u))
        check(state().account == account && activeAudiofonyxCatalog.get() === catalog && tracks.all(account::owns))
        return tracks.onEach(::mediaIdFor)
    }

    internal suspend fun browseLibraryTracks(
        account: SavedAudioAccount, libraryId: String, start: UInt, limit: UInt,
        filter: NativeMusicFilter = NativeMusicFilter(),
    ): Pair<List<FfiTrack>, UInt?> {
        require(libraryId == AUDIOFONYX_LIBRARY_ID)
        val size = limit.coerceIn(1u, 100u)
        val tracks = if (filter.isDefault) audioFonyxTracks(account, start, size) else
            scopedCatalogBrowse(account) { it.filteredTracks(start, size, filter.genre, filter.year, filter.order) }
                .also { rows -> check(rows.all(account::owns)); rows.forEach(::mediaIdFor) }
        return tracks.serverPage(start, size)
    }

    internal suspend fun nativeArtistPage(account: SavedAudioAccount, start: UInt, limit: UInt) =
        scopedCatalogBrowse(account) { catalog ->
            val size = limit.coerceIn(1u, 100u)
            catalog.artists(start, size).serverPage(start, size)
        }

    suspend fun browseArtists(account: SavedAudioAccount, libraryId: String?, start: UInt, limit: UInt): List<FfiMusicEntry> {
        require(libraryId == null || libraryId == AUDIOFONYX_LIBRARY_ID)
        val artists = audioFonyxCatalog(account).artists(start, limit.coerceIn(1u, 100u))
        check(state().account == account)
        return artists.map { FfiMusicEntry(it.id, it.name) }
    }

    suspend fun browseArtistTracks(account: SavedAudioAccount, artistId: String, start: UInt, limit: UInt): List<FfiTrack> {
        val tracks = audioFonyxCatalog(account).artistTracks(artistId, start, limit.coerceIn(1u, 100u))
        check(state().account == account && tracks.all(account::owns))
        return tracks.onEach(::mediaIdFor)
    }

    internal fun artworkAlbumId(track: FfiTrack): String? =
        track.albumId?.takeUnless { track.releaseKind == "podcast" }

    internal fun savedAccounts(): List<SavedAudioAccount> = readAccounts()

    private val coverRequests = kotlinx.coroutines.sync.Semaphore(4)

    internal suspend fun carArtworkBytes(
        account: SavedAudioAccount, kind: CarArtKind, id: String, artistName: String? = null, cacheOnly: Boolean = false,
    ): ByteArray? {
        if (state().account != account) return null
        val revision = if (kind == CarArtKind.Playlist) playlistRevision.value else 0
        val offline = cacheOnly || state().offlineOnly
        // Downloads only know the artist's name, so the cache links it to the picture.
        val portrait = artistName.takeIf { kind == CarArtKind.Artist }
        val bytes = artworkCache.load(account, "$kind:$revision:$id", offline, portrait, false) {
            if (state().account != account || state().offlineOnly) null else fetchArtwork(account, kind, id)
        }
        if (state().account != account) return null
        if (bytes == null && kind == CarArtKind.Artist && !artistName.isNullOrBlank()) {
            return withContext(Dispatchers.Default) { artistMonogram(artistName) }
        }
        return bytes
    }

    private val artworkCache by lazy { ArtworkCache(cacheDir.resolve("covers-v2")) }

    /** A public picture of the catalogue. The request carries nothing of the account and follows no redirect. */
    internal suspend fun catalogArtworkBytes(account: SavedAudioAccount, url: String): ByteArray? =
        artworkCache.load(account, "Catalog:$url", state().offlineOnly, null, false) {
            coverRequests.withPermit {
                withContext(Dispatchers.IO) { NativeStreamRequest(url, emptyMap(), rejectRedirects = true).readBoundedArtwork() }
            }
        }

    private suspend fun fetchArtwork(account: SavedAudioAccount, kind: CarArtKind, id: String): ByteArray? {
        val catalog = audioFonyxCatalog(account)
        val request = when (kind) {
            CarArtKind.Album -> catalog.coverAlbum(id)
            CarArtKind.Track -> {
                val track = tracksByMediaId.values.firstOrNull { it.id == id && account.owns(it) && it.hasCover }
                    ?: return null
                catalog.cover(track)
            }
            CarArtKind.Playlist -> {
                val track = catalog.playlistEntries(id).firstOrNull { account.owns(it.track) && it.track.hasCover }?.track
                    ?: return null
                catalog.cover(track)
            }
            CarArtKind.Artist -> {
                // The server has no artist photos: like the web, show the cover of one of their records.
                val track = catalog.artistTracks(id, 0u, 50u).firstOrNull { account.owns(it) && it.hasCover }
                    ?: return null
                catalog.cover(track)
            }
        }.toNativeRequest(rejectRedirects = true, trustedNetwork = requirePrivateConsent(account.endpoint))
        return try {
            coverRequests.withPermit { withContext(Dispatchers.IO) { request.readBoundedArtwork() } }
                .takeIf { state().account == account }
        } finally {
            request.headers.values.forEach { it.fill(0) }
        }
    }

    internal fun carArtistAlbums(tracks: List<FfiTrack>): List<FfiMusicEntry> =
        tracks.mapNotNull { track -> track.albumId?.let { id -> FfiMusicEntry(id, track.album.orEmpty()) } }
            .distinctBy(FfiMusicEntry::id)

    internal suspend fun downloadCollectionPage(
        account: SavedAudioAccount, id: String, playlist: Boolean, start: UInt, limit: UInt,
    ): FfiTrackPage {
        val catalog = audioFonyxCatalog(account)
        val all = if (playlist) pagedPlaylist(account, id, start).map { it.track } else catalog.album(id).tracks
        check(state().account == account && all.all(account::owns))
        val (tracks, next) = all.pageWithNext(start, limit)
        return FfiTrackPage(emptyList(), tracks.onEach(::mediaIdFor), next)
    }

    suspend fun artistTracks(artistId: String, start: UInt, limit: UInt): List<FfiTrack> =
        browseArtistTracks(checkNotNull(state().account), artistId, start, limit)

    suspend fun albumTracks(albumId: String, start: UInt, limit: UInt): List<FfiTrack> =
        downloadCollectionPage(checkNotNull(state().account), albumId, false, start, limit).tracks

    internal suspend fun nativePodcasts(account: SavedAudioAccount) =
        audioFonyxCatalog(account).podcasts().also { check(state().account == account) }

    internal suspend fun nativePodcastEpisodes(account: SavedAudioAccount, podcastId: String) =
        audioFonyxCatalog(account).readyPodcastEpisodes(podcastId).also { episodes ->
            check(state().account == account && episodes.all { account.owns(it.track) })
            val progress = LocalEpisodeProgress(this)
            episodes.forEach {
                mediaIdFor(it.track)
                progress.link(account, it.track.id, it.id)
            }
            syncEpisodeProgress(account)
        }

    internal fun episodeProgressChanged(account: SavedAudioAccount) {
        listenScope.launch { syncEpisodeProgress(account) }
    }

    /** Reads the server's positions first, so only what is newer here gets sent. */
    private suspend fun syncEpisodeProgress(account: SavedAudioAccount) {
        episodeSync.withLock {
            try {
                if (state().offlineOnly || !hasPlaybackNetwork() || !hasPrivateConsent(account.endpoint)) return
                val catalog = audioFonyxCatalog(account)
                val progress = LocalEpisodeProgress(this)
                val tracks = progress.linked(account)
                catalog.episodeProgress().forEach { row ->
                    val id = tracks[row.episodeId] ?: return@forEach
                    val updatedAt = runCatching { java.time.Instant.parse(row.updatedAt).toEpochMilli() }.getOrNull()
                        ?: return@forEach
                    progress.merge(account, id, row.positionMs.toLong(), row.completed, updatedAt)
                }
                for (checkpoint in progress.unsent(account)) {
                    if (audioFonyxCatalog(account) !== catalog) return
                    catalog.saveEpisodeProgress(checkpoint.episodeId,
                        checkpoint.position.coerceAtLeast(0).toULong(), checkpoint.position < 0)
                    progress.sent(account, checkpoint)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The phone keeps its position and tries again with the next change or connection.
            }
        }
    }

    private val playlistChanges = MutableStateFlow(0)
    internal val playlistRevision = playlistChanges.asStateFlow()

    internal fun canManagePlaylists(account: SavedAudioAccount): Boolean =
        state().account == account && !state().offlineOnly

    internal suspend fun browsePlaylists(account: SavedAudioAccount): List<FfiMusicPlaylist> =
        audioFonyxCatalog(account).playlists().also { check(state().account == account) }

    internal suspend fun playlistPermissions(account: SavedAudioAccount, id: String): FfiPlaylistPermissions {
        val owned = canManagePlaylists(account) && browsePlaylists(account).any { it.id == id }
        // Old servers expose owned lists but can forbid non-admin removals
        // and deletion. Keep append/rename usable without assuming edit support.
        val editable = owned && audioFonyxCatalog(account).playlistCanReorder(id)
        return FfiPlaylistPermissions(editTracks = editable, rename = owned, reorder = editable)
    }

    internal suspend fun playlistEntries(account: SavedAudioAccount, id: String, start: UInt, limit: UInt): FfiPlaylistEntries {
        val entries = pagedPlaylist(account, id, start)
        check(state().account == account && entries.all { account.owns(it.track) })
        val (rows, next) = entries.pageWithNext(start, limit)
        return FfiPlaylistEntries(rows.onEach { mediaIdFor(it.track) }, next)
    }

    private class ReadPlaylist(val key: List<Any>, val at: Long, val entries: List<FfiPlaylistEntry>)

    @Volatile private var readPlaylist: ReadPlaylist? = null

    /** The first page always asks the server; the pages after it reuse that answer for a minute. */
    private suspend fun pagedPlaylist(account: SavedAudioAccount, id: String, start: UInt): List<FfiPlaylistEntry> {
        val key = listOf(account, id, playlistRevision.value)
        val now = android.os.SystemClock.elapsedRealtime()
        readPlaylist?.takeIf { start > 0u && it.key == key && now - it.at < 60_000 }?.let { return it.entries }
        return audioFonyxCatalog(account).playlistEntries(id).also { readPlaylist = ReadPlaylist(key, now, it) }
    }

    private suspend fun <T> changePlaylist(account: SavedAudioAccount, operation: suspend () -> T): T =
        operationLock.withLock {
            check(canManagePlaylists(account))
            operation().also { playlistChanges.update { it + 1 } }
        }

    internal suspend fun createPlaylist(account: SavedAudioAccount, name: String, tracks: List<FfiTrack>): FfiPlaylistCreation =
        changePlaylist(account) {
            check(tracks.all(account::owns))
            val created = audioFonyxCatalog(account).createPlaylist(name, "", tracks)
            FfiPlaylistCreation(created.id, true)
        }

    internal suspend fun renamePlaylist(account: SavedAudioAccount, id: String, name: String): String =
        changePlaylist(account) { audioFonyxCatalog(account).renamePlaylist(id, name).id }

    internal suspend fun appendPlaylist(account: SavedAudioAccount, id: String, tracks: List<FfiTrack>) {
        changePlaylist(account) {
            check(tracks.all(account::owns))
            audioFonyxCatalog(account).appendPlaylistTracks(id, tracks)
        }
    }

    internal suspend fun editableRows(account: SavedAudioAccount, id: String): List<FfiPlaylistEntry> =
        audioFonyxCatalog(account).playlistEntries(id)

    internal suspend fun editPlaylistEntry(
        account: SavedAudioAccount, id: String, expected: List<FfiPlaylistEntry>, index: Int, target: Int?,
    ) {
        changePlaylist(account) {
            require(index in expected.indices && expected.all { account.owns(it.track) })
            val catalog = audioFonyxCatalog(account)
            try {
                if (target == null) catalog.removePlaylistEntry(id, expected[index].token)
                else {
                    require(target in expected.indices)
                    catalog.reorderPlaylist(id, expected.map { it.token }, index.toUInt(), target.toUInt())
                }
            } catch (_: CoreException.PlaylistChanged) {
                throw PlaylistChanged()
            }
        }
    }

    internal suspend fun deletePlaylist(account: SavedAudioAccount, id: String) =
        changePlaylist(account) { audioFonyxCatalog(account).deletePlaylist(id) }

    internal suspend fun favoriteCollections(account: SavedAudioAccount) =
        audioFonyxCatalog(account).favoriteCollections().also { check(state().account == account) }

    internal suspend fun setCollectionFavorite(account: SavedAudioAccount, kind: FfiMusicCollection, id: String, favorite: Boolean) =
        operationLock.withLock {
            audioFonyxCatalog(account).setCollectionFavorite(kind, id, favorite)
            favoriteChanges.update { it + 1 }
        }

    private val favoriteChanges = MutableStateFlow(0)
    internal val favoriteRevision = favoriteChanges.asStateFlow()

    internal suspend fun trackFavorite(account: SavedAudioAccount, track: FfiTrack): Boolean {
        check(account.owns(track))
        while (true) {
            val revision = favoriteRevision.value
            val favorites = audioFonyxCatalog(account).favoriteTracks()
            check(state().account == account && !state().offlineOnly)
            // A change made meanwhile may be missing from this answer.
            if (revision == favoriteRevision.value) return favorites.any { it.id == track.id && account.owns(it) }
        }
    }

    internal suspend fun setTrackFavorite(account: SavedAudioAccount, track: FfiTrack, favorite: Boolean) =
        operationLock.withLock {
            check(state().account == account && !state().offlineOnly && account.owns(track))
            audioFonyxCatalog(account).setTrackFavorite(track, favorite)
            withContext(Dispatchers.IO) {
                favoriteSnapshots.change(account, track, favorite, SMART_FAVORITE_LIMIT)
            }
            favoriteChanges.update { it + 1 }
        }

    internal fun stableMediaId(track: FfiTrack): String =
        trackMediaId(track.serverId, track.accountId, track.provider.toString(), track.id)

    fun mediaIdFor(track: FfiTrack): String {
        val mediaId = stableMediaId(track)
        tracksByMediaId[mediaId] = track
        return mediaId
    }

    fun trackForMediaId(mediaId: String): FfiTrack? = tracksByMediaId[mediaId]

    /** Like [trackForMediaId], but also finds tracks this process has not listed yet. */
    internal suspend fun findTrack(mediaId: String): FfiTrack? {
        trackForMediaId(mediaId)?.let { return it }
        if (!isTrackMediaId(mediaId)) return null
        ensureConnected()
        val account = state().account ?: return null
        val track = downloadedIndex.load(account).tracks.firstOrNull { stableMediaId(it) == mediaId }
            ?: trackIdFromMediaId(mediaId)?.takeUnless { state().offlineOnly }?.let { id ->
                // Another account's ID must not be asked to this server.
                if (trackMediaId(account.serverId, account.accountId, FfiProvider.AUDIOFONYX.toString(), id) != mediaId) null
                else deviceQueueTrack(account, id)
            }
        return track?.takeIf { state().account == account && account.owns(it) }?.also(::mediaIdFor)
    }

    fun replaceRustQueue(tracks: List<FfiTrack>, currentIndex: Int) {
        val index = if (tracks.isEmpty()) 0 else currentIndex.coerceIn(tracks.indices)
        core.replaceQueue(tracks, index.toUInt())
    }

    fun mediaItemFor(track: FfiTrack): MediaItem = playableItem(track, state().offlineOnly)

    internal fun playableItem(track: FfiTrack, cacheOnly: Boolean): MediaItem = MediaItem.Builder()
        .setMediaId(mediaIdFor(track))
        .setMediaMetadata(metadataFor(track, cacheOnly).buildUpon().setIsBrowsable(false).setIsPlayable(true).build())
        .build()

    private fun MediaMetadata.withQuality(label: String?): MediaMetadata {
        if (label == null) return this
        val data = extras?.let { android.os.Bundle(it) } ?: android.os.Bundle()
        data.putString("audiofonyx.quality", label)
        return buildUpon().setExtras(data).build()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    suspend fun prepareTrack(track: FfiTrack, downloadedOnly: Boolean = false, forceOriginal: Boolean = false): MediaItem = withContext(Dispatchers.IO) {
        val account = checkNotNull(state().account)
        check(account.owns(track))
        val file = downloadFiles.audio(account, track)
        if (file != null) {
            val item = playableItem(track, downloadedOnly || state().offlineOnly)
            val average = track.durationSeconds?.takeIf { it.isFinite() && it > 0 }?.let {
                kotlin.math.round(file.length() * .008 / it).toLong()
            }?.takeIf { it > 0 }
            return@withContext item.buildUpon().setUri(android.net.Uri.fromFile(file))
                .setMediaMetadata(item.mediaMetadata.withQuality(average?.let { "≈$it kbps" })).build()
        }
        check(!downloadedOnly && !state().offlineOnly) { uiText(R.string.ui_browse_song_download_missing) }
        val bitrate = playbackSettings.currentQuality().bitrateKbps?.takeIf { it == 96 }
        val catalog = audioFonyxCatalog(account)
        val optimized = if (!forceOriginal && bitrate != null &&
            playbackSettings.state.value.crossfadeSeconds == 0 && track.releaseKind != "podcast") {
            // Without a compact copy the original still plays; one track must not sink its queue.
            try {
                catalog.prepareSeekableMp3(track, bitrate.toUInt())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        } else null
        operationLock.withLock {
            check(!state().offlineOnly && audioFonyxCatalog(account) === catalog)
            val converted = optimized?.takeIf {
                !forceOriginal && playbackSettings.state.value.crossfadeSeconds == 0 &&
                    playbackSettings.currentQuality().bitrateKbps == bitrate
            }
            val streamId = UUID.randomUUID().toString()
            val request = (converted ?: catalog.stream(track)).toNativeRequest(
                rejectRedirects = true, trustedNetwork = requirePrivateConsent(account.endpoint),
                seekableMp3 = converted != null,
            )
            PreparedStreamRegistry.put(streamId, request)
            val item = playableItem(track, false)
            item.buildUpon()
                .setUri("${AudiofonyxStreamDataSource.STREAM_SCHEME}://$streamId")
                .setMimeType(if (converted != null) androidx.media3.common.MimeTypes.AUDIO_MPEG else null)
                .setMediaMetadata(item.mediaMetadata.withQuality(
                    if (converted == null && bitrate != null) uiText(R.string.ui_original_compatible) else null))
                .build()
        }
    }

    internal suspend fun streamingQualities(account: SavedAudioAccount): List<StreamingQuality> {
        val supported = try {
            audioFonyxCatalog(account).seekableMp3Capabilities()?.bitratesKbps.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        return StreamingQuality.entries.filter { option ->
            option.bitrateKbps == null || (option.bitrateKbps == 96 && state().account == account && 96u in supported)
        }
    }

    internal suspend fun smartLists(account: SavedAudioAccount, seed: Int, refreshFavorites: Boolean): SmartLists =
        withContext(Dispatchers.IO) {
            val connection = state()
            check(connection.account == account)
            val history = localListening.history(account)
            val offline = connection.offlineOnly
            val playableIds = if (offline) downloadedIndex.load(account).trackIds else null
            var favoritesUnavailable = false
            val favorites = when {
                offline || !refreshFavorites || !hasPlaybackNetwork() -> favoriteSnapshots.load(account)
                else -> try {
                    fetchSmartFavorites(account)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    favoritesUnavailable = true
                    favoriteSnapshots.load(account)
                }
            }
            check(state().account == account)
            SmartLists(
                makeSmartLists(account, history, favorites, System.currentTimeMillis(), kotlin.random.Random(seed), playableIds),
                favoritesUnavailable,
                offline,
                recentEpisodes = history.asSequence().map { it.track }
                    .filter { it.releaseKind == "podcast" && account.owns(it) && (playableIds == null || it.id in playableIds) }
                    .distinctBy { it.id }.take(10).toList(),
            )
        }

    private suspend fun fetchSmartFavorites(account: SavedAudioAccount): List<FfiTrack> {
        val revision = favoriteRevision.value
        val result = mutableListOf<FfiTrack>()
        var start = 0u
        while (result.size < SMART_FAVORITE_LIMIT) {
            val (tracks, next) = favoritePage(account, start, (SMART_FAVORITE_LIMIT - result.size).toUInt())
            result += tracks
            if (next == null) break
            check(next > start)
            start = next
        }
        operationLock.withLock {
            check(state().account == account && favoriteRevision.value == revision)
            if (hasPlaybackNetwork() && !state().offlineOnly) favoriteSnapshots.save(account, result)
        }
        return result
    }

    internal fun recordQualifiedPlay(account: SavedAudioAccount, track: FfiTrack, playedMs: Long) {
        if (!account.owns(track)) return
        val event = PendingListen(UUID.randomUUID().toString(), track.id, playedMs, System.currentTimeMillis(),
            account.remoteServerId.takeIf { it.isNotBlank() })
        val allowLegacy = state().account == account && !state().offlineOnly && hasPlaybackNetwork()
        listenScope.launch {
            try {
                operationLock.withLock {
                    if (readAccounts().none { it.accountId == account.accountId && it.userId == account.userId }) return@launch
                    listenOutbox.enqueue(account, event)
                    localListening.record(account, track, event.occurredAt)
                }
                flushListens(account, event.takeIf { allowLegacy }?.id, track)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Storage or connectivity failure must not interrupt playback.
            }
        }
    }

    private suspend fun flushListens(account: SavedAudioAccount, legacyEventId: String? = null, legacyTrack: FfiTrack? = null) {
        listenSync.withLock {
            try {
                // In the background: never ask to trust a network from here.
                if (!hasPlaybackNetwork() || !hasPrivateConsent(account.endpoint)) return
                val catalog = audioFonyxCatalog(account)
                val events = listenOutbox.current(account)
                if (events.isEmpty()) return
                if (!catalog.supportsQualifiedListens()) {
                    // Legacy writes are not idempotent. Allow this live event once,
                    // never replay any previously queued events through the old endpoint.
                    val live = events.firstOrNull { it.id == legacyEventId }
                    if (live != null && legacyTrack != null && audioFonyxCatalog(account) === catalog) {
                        if (acknowledgeListen(account, live.id)) catalog.recordListen(legacyTrack)
                    }
                    return
                }
                val instanceId = account.remoteServerId.takeIf { it.isNotBlank() }
                for (event in events.asSequence().filter { it.instanceId == null || it.instanceId == instanceId }.take(32)) {
                    if (audioFonyxCatalog(account) !== catalog) return
                    catalog.submitQualifiedListen(event.trackId, event.id, event.playedMs.toULong(),
                        java.time.Instant.ofEpochMilli(event.occurredAt).toString(), event.instanceId ?: instanceId)
                    // The native bridge only returns on acknowledged or permanently
                    // rejected events. Timeouts, auth and transport failures retain it.
                    if (!acknowledgeListen(account, event.id)) return
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Retry the same event, with the same account, after reconnect.
                checkCredential()
            }
        }
    }

    private suspend fun acknowledgeListen(account: SavedAudioAccount, eventId: String): Boolean =
        operationLock.withLock {
            if (readAccounts().none { it.accountId == account.accountId && it.userId == account.userId }) return@withLock false
            listenOutbox.acknowledge(account, eventId)
            true
        }

    internal data class ListeningPage(val entries: List<ListeningEntry>, val next: UInt?, val capped: Boolean)

    internal suspend fun historyPageFor(account: SavedAudioAccount, offset: UInt): ListeningPage {
        val page = audioFonyxCatalog(account).historyPage(offset, 100u)
        check(state().account == account && page.entries.all { account.owns(it.track) })
        val entries = page.entries.mapNotNull { entry ->
            val timestamp = runCatching { java.time.Instant.parse(entry.playedAt).toEpochMilli() }.getOrNull()
                ?: return@mapNotNull null
            ListeningEntry(entry.track.also(::mediaIdFor), timestamp, entry.id)
        }
        return ListeningPage(entries, page.next, page.capped)
    }

    internal suspend fun historyFor(account: SavedAudioAccount): List<ListeningEntry> {
        if (!account.isAudioFonyx || state().offlineOnly) return localListening.history(account)
        val rows = audioFonyxCatalog(account).history(200u)
        check(state().account == account && rows.all { account.owns(it.track) })
        return rows.mapNotNull { entry ->
            val timestamp = runCatching { java.time.Instant.parse(entry.playedAt).toEpochMilli() }.getOrNull()
                ?: return@mapNotNull null
            ListeningEntry(entry.track.also(::mediaIdFor), timestamp)
        }.sortedByDescending(ListeningEntry::playedAt)
    }

    internal suspend fun lyrics(
        account: SavedAudioAccount,
        track: FfiTrack,
    ): List<org.audiofonyx.core.FfiLyricLine>? = withContext(Dispatchers.IO) {
        check(state().account == account && account.owns(track))
        if (track.releaseKind == "podcast") return@withContext null
        downloadFiles.savedLyrics(account, track)?.let { return@withContext it }
        if (state().offlineOnly || !hasPlaybackNetwork()) return@withContext null
        val result = audioFonyxCatalog(account).lyrics(track)
        if (state().account != account) return@withContext null
        runCatching { downloadFiles.saveLyrics(account, track, result.lines) }
        result.lines
    }

    internal fun downloadQualities(account: SavedAudioAccount): List<DownloadQuality> =
        if (state().account == account) listOf(DownloadQuality.Original) else emptyList()

    private suspend fun downloadTrack(
        account: SavedAudioAccount,
        track: FfiTrack,
        destination: java.io.File,
        quality: DownloadQuality,
        network: DownloadNetwork,
        progress: (Int?) -> Unit,
    ) {
        val connection = state()
        check(connection.account == account && account.owns(track))
        if (quality !in downloadQualities(account)) throw DownloadQualityUnavailable()
        val native = audioFonyxCatalog(account).stream(track).toNativeRequest(rejectRedirects = true, trustedNetwork = requirePrivateConsent(account.endpoint))
        try {
            copyAudio(
                request = native,
                destination = destination,
                progress = progress,
                open = { url -> (network.wifi?.openConnection(url, java.net.Proxy.NO_PROXY) ?: url.openConnection(java.net.Proxy.NO_PROXY)) as java.net.HttpURLConnection },
                checkNetwork = {
                    val current = downloadSettings.network()
                    if (!current.allowed || (current.wifi != null && current.wifi != network.wifi)) {
                        throw DownloadNetworkChanged()
                    }
                },
            )
        } finally {
            native.headers.values.forEach { it.fill(0) }
        }
        check(state().account == account)
    }

    // Only the Media3 service knows the resolved URI. Controllers can omit it.
    // MediaController may expose a different shuffle order from the service.
    internal data class Upcoming(val current: Int, val currentId: String, val index: Int, val mediaId: String)
    private val nextTrack = MutableStateFlow<Upcoming?>(null)
    internal val upcoming = nextTrack.asStateFlow()
    internal fun updateUpcoming(value: Upcoming?) { nextTrack.value = value }

    internal data class PlayingSource(val mediaId: String, val label: String, val format: String?)
    private val source = MutableStateFlow<PlayingSource?>(null)
    internal val playingSource = source.asStateFlow()

    internal fun updateSource(mediaId: String?, local: Boolean, format: String? = null) {
        val account = state().account
        source.value = if (mediaId == null || account == null) null else PlayingSource(
            mediaId, when {
                local -> uiText(R.string.ui_browse_local_download)
                else -> "AudioFonyx"
            }, format,
        )
    }

    fun releasePreparedStream(streamId: String) {
        PreparedStreamRegistry.remove(streamId)
    }

    internal suspend fun renameSavedAccount(accountId: String, name: String): AudioConnectionState =
        operationLock.withLock {
            withContext(Dispatchers.IO) {
                val label = name.trim().takeIf(String::isNotEmpty) ?: error(uiText(R.string.ui_browse_enter_name))
                val accounts = readAccounts()
                check(accounts.any { it.accountId == accountId })
                val updated = accounts.map { if (it.accountId == accountId) it.copy(displayName = label) else it }
                check(writeAccounts(updated).commit())
                val current = state()
                current.copy(
                    account = updated.firstOrNull { it.accountId == current.account?.accountId },
                    availableAccounts = updated,
                    message = uiText(R.string.ui_browse_name_saved),
                ).also(::publishConnection)
            }
        }

    internal suspend fun removeSavedAccount(accountId: String): AudioConnectionState =
        operationLock.withLock {
            withContext(Dispatchers.IO) {
                val accounts = readAccounts()
                val removed = accounts.firstOrNull { it.accountId == accountId } ?: return@withContext state()
                val remaining = accounts.filterNot { it.accountId == accountId }
                val update = writeAccounts(remaining)
                if (preferredAccount(accounts)?.accountId == accountId) {
                    update.remove(ACTIVE_ACCOUNT_KEY)
                }
                check(update.queueCredentialDeletion(removed.credentialReference).commit())

                val current = state()
                val next = if (current.account?.accountId == accountId) {
                    SharedPlayerRegistry.clearQueue()
                    AudioConnectionState(availableAccounts = remaining, message = uiText(R.string.ui_browse_account_removed))
                        .also(::publishConnection).also { clearCatalogs() }
                } else {
                    current.copy(availableAccounts = remaining, message = uiText(R.string.ui_browse_account_removed)).also(::publishConnection)
                }
                playbackResume.clear(removed)
                localListening.clear(removed)
                listenOutbox.clear(removed)
                preferences.edit().remove(albumViewKey(removed)).remove(homeKey(removed)).apply()
                carArtwork.forget(removed)
                artworkCache.clear(removed)
                favoriteSnapshots.clear(removed)
                downloads.clear(removed)
                retryCredentialCleanup()
                next
            }
        }

    private fun clearCatalogs() {
        activeAudiofonyxCatalog.getAndSet(null)?.close()
        PreparedStreamRegistry.clear()
        tracksByMediaId.clear()
        core.clearActiveAccount()
    }

    private fun libraryMessage(tracks: List<FfiTrack>): String? =
        if (tracks.isEmpty()) uiText(R.string.ui_browse_no_visible_tracks) else null

    // A refresh may finish before the activity receives its initial connection.
    // Keep notices separate from the revision that invalidates browsing results.
    private fun <T> List<T>.page(start: UInt, limit: UInt): List<T> {
        val from = minOf(start.toULong(), size.toULong()).toInt()
        val end = minOf(from.toULong() + limit.toULong(), size.toULong()).toInt()
        return subList(from, end)
    }

    private fun metadataFor(track: FfiTrack, cacheOnly: Boolean = false): MediaMetadata {
        val title = track.title.trim().ifBlank { getString(R.string.car_unknown_track) }
        val artist = track.artist?.trim()?.takeIf(String::isNotEmpty)
        val album = track.album?.trim()?.takeIf(String::isNotEmpty)
        return MediaMetadata.Builder()
            .setTitle(title)
            .setDisplayTitle(title)
            .setArtist(artist)
            .setAlbumTitle(album)
            .setTrackNumber(track.trackNumber?.toInt()?.takeIf { it > 0 })
            .setDiscNumber(track.discNumber?.toInt()?.takeIf { it > 0 })
            .setSubtitle(listOfNotNull(artist, album).distinct().joinToString(" · ").takeIf(String::isNotEmpty))
            .setMediaType(if (track.releaseKind == "podcast") MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE else MediaMetadata.MEDIA_TYPE_MUSIC)
            .setDurationMs(track.durationSeconds?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() })
            .setArtworkUri(state().account?.takeIf { it.owns(track) }?.let { account ->
                val albumId = artworkAlbumId(track)
                if (albumId != null) carArtwork.uri(account, CarArtKind.Album, albumId, cacheOnly = cacheOnly)
                else carArtwork.uri(account, CarArtKind.Track, track.id, cacheOnly = cacheOnly)
            })
            .build()
    }

    private fun FfiStreamRequest.toNativeRequest(rejectRedirects: Boolean = false, trustedNetwork: Network? = null, seekableMp3: Boolean = false): NativeStreamRequest {
        val requestHeaders = LinkedHashMap<String, ByteArray>()
        headers.forEach { header -> requestHeaders[header.name] = header.value }
        return NativeStreamRequest(uri, requestHeaders, rejectRedirects, trustedNetwork, seekableMp3)
    }

    private fun saveAccount(account: SavedAudioAccount): String? {
        val accounts = readAccounts().toMutableList()
        val old = accounts.indexOfFirst { it.accountId == account.accountId }
        val oldCredential = if (old >= 0) accounts.removeAt(old).credentialReference else null
        accounts.add(account)
        val update = writeAccounts(accounts).putString(ACTIVE_ACCOUNT_KEY, account.accountId)
        if (oldCredential != null && oldCredential != account.credentialReference) {
            update.queueCredentialDeletion(oldCredential)
        }
        check(update.commit())
        return oldCredential
    }

    private fun writeAccounts(accounts: List<SavedAudioAccount>): SharedPreferences.Editor {
        val json = JSONArray()
        accounts.forEach { saved ->
            json.put(JSONObject().apply {
                put("serverId", saved.serverId)
                put("accountId", saved.accountId)
                put("provider", saved.provider)
                put("displayName", saved.displayName)
                put("endpoint", saved.endpoint)
                put("userId", saved.userId)
                put("username", saved.username)
                put("credentialReference", saved.credentialReference)
                put("deviceId", saved.deviceId)
                put("remoteServerId", saved.remoteServerId)
            })
        }
        return preferences.edit().putString(ACCOUNTS_KEY, json.toString())
    }

    private fun SharedPreferences.Editor.queueCredentialDeletion(reference: String) = putStringSet(
        PENDING_CREDENTIAL_DELETES_KEY,
        preferences.getStringSet(PENDING_CREDENTIAL_DELETES_KEY, emptySet()).orEmpty() + reference,
    )

    private fun retryCredentialCleanup() {
        // Cleanup is best effort. A failure must never roll back a committed login.
        runCatching { cleanupUnusedCredentials() }
    }

    private fun cleanupUnusedCredentials() {
        val pending = preferences.getStringSet(PENDING_CREDENTIAL_DELETES_KEY, emptySet()).orEmpty().toMutableSet()
        if (pending.isEmpty()) return
        val inUse = parseAccounts().mapTo(mutableSetOf()) { it.credentialReference }
        val removed = pending.filter { reference ->
            reference !in inUse && runCatching { credentials.delete(reference) }.isSuccess
        }
        if (removed.isNotEmpty()) {
            pending.removeAll(removed.toSet())
            check(preferences.edit().putStringSet(PENDING_CREDENTIAL_DELETES_KEY, pending).commit())
        }
    }

    private fun readAccounts(): List<SavedAudioAccount> = runCatching { parseAccounts().filter { it.isAudioFonyx } }.getOrDefault(emptyList())

    private fun parseAccounts(): List<SavedAudioAccount> {
        val saved = preferences.getString(ACCOUNTS_KEY, null)
        val json = JSONArray(saved ?: "[]")
        return (0 until json.length()).map { index ->
            val entry = json.getJSONObject(index)
            SavedAudioAccount(
                provider = entry.getString("provider"),
                serverId = entry.getString("serverId"),
                accountId = entry.getString("accountId"),
                displayName = entry.optString("displayName", entry.getString("endpoint")),
                endpoint = entry.getString("endpoint"),
                userId = entry.optString("userId", ""),
                username = entry.getString("username"),
                credentialReference = entry.getString("credentialReference"),
                deviceId = entry.optString("deviceId", ""),
                remoteServerId = entry.optString("remoteServerId", ""),
            )
        }
    }

    private companion object {
        const val RECONNECT_FIRST_MS = 3_000L
        const val RECONNECT_LONGEST_MS = 600_000L
        const val MAX_VOICE_TRACKS = 600
        const val SMART_FAVORITE_LIMIT = 500
        const val PREFERENCES = "audiofonyx.account-metadata.v2"
        const val ACCOUNTS_KEY = "saved_accounts"
        const val ACTIVE_ACCOUNT_KEY = "active_audiofonyx_account"
        const val PENDING_CREDENTIAL_DELETES_KEY = "pending_credential_deletes"
        const val PROVIDER_AUDIOFONYX = "audiofonyx"
        const val AUDIOFONYX_LIBRARY_ID = "audiofonyx:music"
    }
}
