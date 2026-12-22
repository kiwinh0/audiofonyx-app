package org.audiofonyx.app.playback

/** Compile alongside QueueImportSelection.kt and run the resulting JVM entry point. */
fun main() {
    check(selectedQueueIndex(listOf("a", "a", "b", "a"), "b") == 2)
    check(selectedQueueIndex(listOf("a", "a", "b"), "a") == -1)
    check(selectedQueueIndex(listOf("a"), "missing") == -1)
    check(selectedQueueIndex(emptyList(), "a") == -1)
    check(selectedQueueIndex(listOf("a", "b", "a"), "a", 2u) == 2)
    check(selectedQueueIndex(listOf("a", "b", "a"), "a", 1u) == -1)
    check(selectedQueueIndex(listOf("a"), "a", UInt.MAX_VALUE) == -1)
    println("Queue occurrence selection checks passed.")
}
