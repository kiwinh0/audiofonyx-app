package org.audiofonyx.app.playback

import org.audiofonyx.app.R
import org.audiofonyx.app.uiText

internal enum class EqualizerPreset(private val labelRes: Int, val gains: List<Int>) {
    Flat(R.string.ui_equalizer_flat, listOf(0, 0, 0, 0, 0)),
    Bass(R.string.ui_equalizer_bass, listOf(5, 3, 0, -1, -2)),
    Voice(R.string.ui_equalizer_voices, listOf(-3, -1, 2, 4, 0)),
    Treble(R.string.ui_equalizer_treble, listOf(-2, -1, 0, 3, 5)),;

    val label: String get() = uiText(labelRes)
}

internal data class EqualizerCurve(
    val enabled: Boolean = false,
    val gains: List<Int> = EqualizerPreset.Flat.gains,
) {
    companion object {
        val frequencies = listOf(60, 250, 1_000, 4_000, 12_000)
        const val MAX_GAIN = 9
    }
}
