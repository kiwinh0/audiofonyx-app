package org.audiofonyx.app.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

internal data class FadeLevel(val outgoing: Float, val incoming: Float)

internal fun fadeLevel(elapsedMs: Long, durationMs: Long): FadeLevel {
    if (durationMs <= 0) return FadeLevel(1f, 0f)
    val angle = (elapsedMs.toDouble() / durationMs).coerceIn(0.0, 1.0) * (PI / 2)
    val outgoing = cos(angle)
    val incoming = sin(angle)
    val normalization = (outgoing + incoming).coerceAtLeast(1.0)
    return FadeLevel((outgoing / normalization).toFloat(), (incoming / normalization).toFloat())
}

internal fun overlapDuration(requested: Long, outgoing: Long, incoming: Long?): Long =
    minOf(requested, outgoing / 2, incoming?.div(2) ?: requested).coerceAtLeast(0)

internal class PeakingFilter(sampleRate: Int, frequency: Int, gainDb: Int) {
    private val amplitude = 10.0.pow(gainDb / 40.0)
    private val omega = 2 * PI * frequency / sampleRate
    private val alpha = sin(omega) / 2
    private val a0 = 1 + alpha / amplitude
    private val a1 = -2 * cos(omega) / a0
    private val a2 = (1 - alpha / amplitude) / a0
    private val b0 = (1 + alpha * amplitude) / a0
    private val b2 = (1 - alpha * amplitude) / a0
    private var z1 = 0.0
    private var z2 = 0.0

    fun process(input: Double): Double {
        val output = b0 * input + z1
        z1 = a1 * (input - output) + z2
        z2 = b2 * input - a2 * output
        return output
    }
}
