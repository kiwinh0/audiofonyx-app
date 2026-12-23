package org.audiofonyx.app.playback

/** Compile alongside TrackMediaId.kt and run the resulting JVM entry point. */
fun main() {
    val track = trackMediaId("server", "account", "AUDIOFONYX", "42")
    check(isTrackMediaId(track))
    check(trackIdFromMediaId(track) == "42")
    check(trackMediaId("server", "account", "AUDIOFONYX", "42") == track)
    check(trackMediaId("server", "other", "AUDIOFONYX", "42") != track)
    check(trackIdFromMediaId(trackMediaId("s", "a", "p", "x:y")) == "x:y")
    check(trackIdFromMediaId("audiofonyx:track:0f8fad5b-d9cb-469f-a165-70867728950e") == null)
    check(trackIdFromMediaId("audiofonyx:download:$track") == null)
    check(parseCollectionMediaId("audiofonyx:album:account:7:100:3:$track") ==
        CollectionMediaId("audiofonyx:album:account:7", 100u, 3, track))
    check(parseCollectionMediaId(track) == null)
    check(parseCollectionMediaId("audiofonyx:download:$track") == null)
    check(parseCollectionMediaId("parent:0:-1:$track") == null)
    println("Track media ID checks passed.")
}
