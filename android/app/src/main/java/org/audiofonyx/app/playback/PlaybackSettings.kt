package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.edit
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal enum class StreamingQuality(private val labelRes: Int, val bitrateKbps: Int?) {
    Original(R.string.ui_original_compatible, null),
    Standard(R.string.ui_quality_standard, 160),
    Compact(R.string.ui_seekable_mp3_label, 96),;

    val label: String get() = uiText(labelRes)
}

internal enum class ReplayGainMode(private val labelRes: Int) {
    Off(R.string.ui_off), Track(R.string.ui_per_track), Album(R.string.ui_per_album),;

    val label: String get() = uiText(labelRes)
}

internal data class PlaybackOptions(
    val wifi: StreamingQuality,
    val mobile: StreamingQuality,
    val replayGain: ReplayGainMode,
    val crossfadeSeconds: Int,
    val equalizer: EqualizerCurve,
)

internal data class ExplicitQualityChange(val credentialReference: String, val mobile: Boolean, val quality: StreamingQuality)

internal class PlaybackSettings(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.streaming.v1", Context.MODE_PRIVATE)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val options = MutableStateFlow(
        PlaybackOptions(
            wifi = preference("seekableWifiQuality", StreamingQuality.Original),
            mobile = preference("seekableMobileQuality", StreamingQuality.Original),
            replayGain = preference("replayGain", ReplayGainMode.Off),
            crossfadeSeconds = preferences.getInt("crossfadeSeconds", 0).coerceIn(0, MAX_CROSSFADE_SECONDS),
            equalizer = EqualizerCurve(
                enabled = preferences.getBoolean("equalizerEnabled", false),
                gains = EqualizerCurve.frequencies.mapIndexed { index, _ ->
                    preferences.getInt("equalizerBand$index", 0).coerceIn(-EqualizerCurve.MAX_GAIN, EqualizerCurve.MAX_GAIN)
                },
            ),
        ),
    )
    val state = options.asStateFlow()
    private val explicitQualityChanges = MutableSharedFlow<ExplicitQualityChange>(
        extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val qualityChanges = explicitQualityChanges.asSharedFlow()

    fun isMobile(): Boolean {
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> true
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> false
            else -> !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    }

    fun currentQuality(): StreamingQuality = state.value.let { if (isMobile()) it.mobile else it.wifi }

    fun setQuality(credentialReference: String, mobile: Boolean, quality: StreamingQuality) {
        val prior = if (mobile) state.value.mobile else state.value.wifi
        if (prior == quality) return
        preferences.edit { putString(if (mobile) "seekableMobileQuality" else "seekableWifiQuality", quality.name) }
        options.update { if (mobile) it.copy(mobile = quality) else it.copy(wifi = quality) }
        explicitQualityChanges.tryEmit(ExplicitQualityChange(credentialReference, mobile, quality))
    }

    fun setReplayGain(mode: ReplayGainMode) {
        preferences.edit { putString("replayGain", mode.name) }
        options.update { it.copy(replayGain = mode) }
    }

    fun setCrossfade(seconds: Int) {
        val safe = seconds.coerceIn(0, MAX_CROSSFADE_SECONDS)
        preferences.edit { putInt("crossfadeSeconds", safe) }
        options.update { it.copy(crossfadeSeconds = safe) }
    }

    fun setEqualizerEnabled(enabled: Boolean) {
        preferences.edit { putBoolean("equalizerEnabled", enabled) }
        options.update { it.copy(equalizer = it.equalizer.copy(enabled = enabled)) }
    }

    fun setEqualizerBand(index: Int, gain: Int) {
        if (index !in EqualizerCurve.frequencies.indices) return
        val safe = gain.coerceIn(-EqualizerCurve.MAX_GAIN, EqualizerCurve.MAX_GAIN)
        preferences.edit { putInt("equalizerBand$index", safe) }
        options.update { state ->
            state.copy(equalizer = state.equalizer.copy(gains = state.equalizer.gains.toMutableList().apply { set(index, safe) }))
        }
    }

    fun setEqualizerPreset(preset: EqualizerPreset) {
        preferences.edit {
            preset.gains.forEachIndexed { index, gain -> putInt("equalizerBand$index", gain) }
        }
        options.update { it.copy(equalizer = it.equalizer.copy(gains = preset.gains)) }
    }

    companion object {
        const val MAX_CROSSFADE_SECONDS = 12
    }

    private inline fun <reified T : Enum<T>> preference(key: String, default: T): T =
        enumValues<T>().firstOrNull { it.name == preferences.getString(key, null) } ?: default
}
