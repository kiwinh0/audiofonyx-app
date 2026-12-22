package org.audiofonyx.app.playback

/** Older servers omit the index; a selected duplicate must never be guessed. */
internal fun selectedQueueIndex(ids: List<String>, current: String, explicit: UInt? = null): Int {
    if (current.isBlank()) return -1
    if (explicit != null) {
        if (explicit > Int.MAX_VALUE.toUInt()) return -1
        val index = explicit.toInt()
        return index.takeIf { ids.getOrNull(it) == current } ?: -1
    }
    return ids.withIndex().filter { it.value == current }.singleOrNull()?.index ?: -1
}
