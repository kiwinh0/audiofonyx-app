package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class DownloadQuality(private val labelRes: Int, val bitrateKbps: Int?) {
    Original(R.string.ui_original, null),
    Standard(R.string.ui_quality_standard, 160),
    Compact(R.string.ui_quality_compact, 96),;

    val label: String get() = uiText(labelRes)
}

internal data class DownloadOptions(
    val wifiOnly: Boolean = false,
    val quality: DownloadQuality = DownloadQuality.Original,
)

internal data class DownloadNetwork(val allowed: Boolean, val wifi: Network? = null)

internal class DownloadSettings(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.downloads.v1", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val options = MutableStateFlow(
        DownloadOptions(
            wifiOnly = preferences.getBoolean("wifiOnly", false),
            quality = DownloadQuality.entries.firstOrNull { it.name == preferences.getString("quality", null) }
                ?: DownloadQuality.Original,
        ),
    )
    val state = options.asStateFlow()

    fun setWifiOnly(enabled: Boolean) {
        preferences.edit { putBoolean("wifiOnly", enabled) }
        options.update { it.copy(wifiOnly = enabled) }
    }

    fun setQuality(quality: DownloadQuality) {
        preferences.edit { putString("quality", quality.name) }
        options.update { it.copy(quality = quality) }
    }

    fun network(): DownloadNetwork {
        if (!state.value.wifiOnly) return DownloadNetwork(connectivity.activeNetwork != null)
        val network = connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(network)
        return if (network != null && capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        ) DownloadNetwork(true, network) else DownloadNetwork(false)
    }

    suspend fun awaitNetwork(): DownloadNetwork {
        network().let { if (it.allowed) return it }
        return changes.combine(state) { _, _ -> network() }.first { it.allowed }
    }

    // Android allows an app about a hundred network callbacks: every waiting download shares one.
    private val changes = connectivity.networkChanges()
        .shareIn(CoroutineScope(SupervisorJob() + Dispatchers.Default), SharingStarted.WhileSubscribed(), replay = 1)
}

internal class DownloadNetworkChanged : java.io.IOException()
internal class DownloadQualityUnavailable : java.io.IOException()

internal fun ConnectivityManager.networkChanges() = callbackFlow {
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { trySend(Unit) }
        override fun onLost(network: Network) { trySend(Unit) }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) { trySend(Unit) }
    }
    registerDefaultNetworkCallback(callback)
    trySend(Unit)
    awaitClose { unregisterNetworkCallback(callback) }
}
