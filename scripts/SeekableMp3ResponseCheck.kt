package org.audiofonyx.app.playback

/** Compile alongside SeekableMp3Response.kt and run the resulting JVM entry point. */
fun main() {
    val etag = "\"asset-v1\""
    check(seekableMp3Tag(200, 0, 100, "audio/mpeg", null, etag) == etag)
    check(seekableMp3Tag(206, 80, 20, "audio/mpeg", "bytes 80-99/100", etag) == etag)
    check(seekableMp3Tag(200, 80, 100, "audio/mpeg", null, etag) == null)
    check(seekableMp3Tag(206, 80, 20, "audio/mpeg", "bytes 80-100/100", etag) == null)
    check(seekableMp3Tag(206, 80, 20, "audio/mpeg", "bytes 81-100/101", etag) == null)
    check(seekableMp3Tag(206, 80, 19, "audio/mpeg", "bytes 80-99/100", etag) == null)
    check(seekableMp3Tag(206, 80, 20, "audio/mpeg", "bytes 80-99/*", etag) == null)
    check(seekableMp3Tag(200, 0, 100, "audio/flac", null, etag) == null)
    check(seekableMp3Tag(200, 0, -1, "audio/mpeg", null, etag) == null)
    check(seekableMp3Tag(200, 0, 100, "audio/mpeg", null, "W/$etag") == null)
    println("Seekable MP3 response checks passed.")
}
