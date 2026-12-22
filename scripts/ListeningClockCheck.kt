package org.audiofonyx.app.playback

/**
 * Standalone regression check: compile this and ListeningClock.kt together with
 * kotlinc -include-runtime -d listening-check.jar, then java -jar listening-check.jar.
 */
fun main() {
    val clock = ListeningClock()
    fun sample(t: Long, p: Long, playing: Boolean, duration: Long? = 10_000L, speed: Float = 1f) =
        clock.sample(t, p, playing, duration, speed)
    check(sample(1_000, 0, true) == null)
    for (i in 1L..4L) check(sample(1_000 + i * 1_000, i * 1_000, true) == null)
    check(sample(6_000, 5_000, true) == 5_000L)
    check(sample(7_000, 6_000, true) == null)

    clock.reset()
    check(sample(10_000, 0, true) == null)
    check(sample(11_000, 0, false) == null) // Buffering.
    check(sample(13_000, 0, false) == null) // Paused.
    clock.rebase(13_500, 7_000, false) // Seek does not contribute.
    check(sample(14_000, 7_000, true) == null)
    check(sample(15_000, 7_500, true, 6_000, .5f) == null)
    check(sample(16_000, 8_000, true, 6_000, .5f) == null)
    check(sample(17_000, 8_500, true, 6_000, .5f) == 3_000L)

    clock.reset()
    check(sample(20_000, 0, true, null) == null)
    check(sample(50_000, 30_000, true, null) == null) // Process suspended.
    for (i in 1L..29L) check(sample(50_000 + i * 1_000, 30_000 + i * 1_000, true, null) == null)
    check(sample(80_000, 60_000, true, null) == 30_000L)
    clock.reset()
    check(sample(100_000, 20_000, true) == null)
    for (i in 1L..4L) check(sample(100_000 + i * 1_000, 20_000 + i * 1_000, true) == null)
    // Swapping Original and MP3 rebases the same occurrence without resetting its history.
    clock.rebase(108_000, 24_000, false)
    check(sample(109_000, 24_000, true) == null)
    check(sample(110_000, 25_000, true) == 5_000L)
    clock.rebase(120_000, 25_000, false)
    check(sample(121_000, 25_000, true) == null)
    for (i in 1L..6L) check(sample(121_000 + i * 1_000, 25_000 + i * 1_000, true) == null)
    println("Listening clock checks passed.")
}
