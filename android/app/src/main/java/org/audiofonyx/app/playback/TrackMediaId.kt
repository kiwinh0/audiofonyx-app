package org.audiofonyx.app.playback

import java.util.UUID

private const val TRACK_MEDIA_PREFIX = "audiofonyx:track:"

/**
 * A car keeps media IDs after this process ends. The hash ties the ID to one
 * account; the server's own ID lets the track be found again.
 */
internal fun trackMediaId(serverId: String, accountId: String, provider: String, trackId: String): String {
    val identity = "$serverId\u0000$accountId\u0000$provider\u0000$trackId"
    return "$TRACK_MEDIA_PREFIX${UUID.nameUUIDFromBytes(identity.toByteArray())}:$trackId"
}

/** Server ID inside a media ID, or null for other items and for IDs from older versions. */
internal fun trackIdFromMediaId(mediaId: String): String? =
    if (!mediaId.startsWith(TRACK_MEDIA_PREFIX)) null
    else mediaId.removePrefix(TRACK_MEDIA_PREFIX).substringAfter(':', "").takeIf(String::isNotEmpty)

internal fun isTrackMediaId(mediaId: String): Boolean = mediaId.startsWith(TRACK_MEDIA_PREFIX)

internal data class CollectionMediaId(val parent: String, val start: UInt, val position: Int, val trackMediaId: String)

/** Splits the "parent:start:position:track" ID of a row inside an album, artist or playlist. */
internal fun parseCollectionMediaId(mediaId: String): CollectionMediaId? {
    val split = mediaId.lastIndexOf(":$TRACK_MEDIA_PREFIX")
    if (split < 0) return null
    val row = mediaId.substring(0, split)
    val position = row.substringAfterLast(':').toIntOrNull()?.takeIf { it >= 0 } ?: return null
    val rest = row.substringBeforeLast(':', "")
    val start = rest.substringAfterLast(':').toUIntOrNull() ?: return null
    val parent = rest.substringBeforeLast(':', "").takeIf(String::isNotEmpty) ?: return null
    return CollectionMediaId(parent, start, position, mediaId.substring(split + 1))
}
