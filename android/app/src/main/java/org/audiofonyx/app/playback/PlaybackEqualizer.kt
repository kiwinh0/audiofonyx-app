package org.audiofonyx.app.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

@UnstableApi
internal class PlaybackEqualizer : BaseAudioProcessor() {
    @Volatile var curve = EqualizerCurve()
    private var applied: EqualizerCurve? = null
    private var filters = emptyArray<Array<PeakingFilter>>()
    private var headroom = 1.0

    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioFormat.NOT_SET

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val settings = curve
        if (applied != settings) {
            applied = settings
            val bands = EqualizerCurve.frequencies.zip(settings.gains)
                .filter { (frequency, gain) -> gain != 0 && frequency < inputAudioFormat.sampleRate / 2 }
            filters = if (settings.enabled && bands.isNotEmpty()) Array(inputAudioFormat.channelCount) {
                bands.map { (frequency, gain) -> PeakingFilter(inputAudioFormat.sampleRate, frequency, gain) }.toTypedArray()
            } else emptyArray()
            val boost = if (filters.isNotEmpty()) bands.sumOf { (_, gain) -> gain.coerceAtLeast(0) } else 0
            headroom = 10.0.pow(-boost / 20.0)
        }

        if (filters.isEmpty()) {
            output.put(inputBuffer)
        } else {
            while (inputBuffer.remaining() >= inputAudioFormat.bytesPerFrame) {
                for (channel in filters) {
                    var value = inputBuffer.short * headroom
                    for (filter in channel) value = filter.process(value)
                    output.putShort(value.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
                }
            }
        }
        output.flip()
    }

    override fun onFlush(streamMetadata: androidx.media3.common.audio.AudioProcessor.StreamMetadata) {
        applied = null
        filters = emptyArray()
    }
}

