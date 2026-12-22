package org.audiofonyx.app.playback

private val mp3ByteRange = Regex("""bytes (\d+)-(\d+)/(\d+)""")

internal fun seekableMp3Tag(
    status: Int, position: Long, length: Long, contentType: String?, range: String?, etag: String?,
): String? {
    if (position < 0 || length <= 0 ||
        contentType?.substringBefore(';')?.trim()?.equals("audio/mpeg", ignoreCase = true) != true) return null
    if (etag == null || etag.length < 2 || etag.first() != '"' || etag.last() != '"' ||
        etag.substring(1, etag.lastIndex).any { it == '"' || it <= ' ' }) return null
    when (status) {
        200 -> if (position != 0L || range != null) return null
        206 -> {
            val groups = mp3ByteRange.matchEntire(range.orEmpty())?.groupValues ?: return null
            val start = groups[1].toLongOrNull() ?: return null
            val end = groups[2].toLongOrNull() ?: return null
            val total = groups[3].toLongOrNull() ?: return null
            if (start != position || end < start || total <= end || end - start + 1 != length) return null
        }
        else -> return null
    }
    return etag
}
