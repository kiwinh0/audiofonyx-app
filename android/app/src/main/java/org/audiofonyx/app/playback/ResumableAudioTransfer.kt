package org.audiofonyx.app.playback

import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.Proxy
import java.net.URL
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.coroutineContext

private const val MAX_AUDIO_BYTES = 1024L * 1024 * 1024
private val contentRange = Regex("""bytes (\d+)-(\d+)/(\d+)""")

internal suspend fun copyAudio(
    request: NativeStreamRequest,
    destination: File,
    progress: (Int?) -> Unit,
    open: (URL) -> HttpURLConnection = { it.openConnection(Proxy.NO_PROXY) as HttpURLConnection },
    checkNetwork: () -> Unit = {},
) {
    val validatorFile = File(destination.parentFile, "audio.validator")
    try {
        val endpoint = URI(request.uri)
        require(endpoint.scheme in listOf("https", "http") && !endpoint.host.isNullOrBlank())
        require(endpoint.userInfo == null && endpoint.fragment == null)
        val validator = if (validatorFile.isFile && validatorFile.length() in 1..1024) {
            validatorFile.readText().takeIf { isStrongEtag(it) || parseHttpDate(it) != null }
        } else null
        val initialOffset = destination.length().takeIf { validator != null && it in 1 until MAX_AUDIO_BYTES } ?: 0L
        if (initialOffset > 0 && copyResponse(endpoint, request, destination, validatorFile, initialOffset, validator, progress, open, checkNetwork)) {
            return
        }
        check(copyResponse(endpoint, request, destination, validatorFile, 0, null, progress, open, checkNetwork))
    } finally {
        request.headers.values.forEach { it.fill(0) }
    }
}

/** False requests a fresh transfer when a server cannot confirm the partial representation. */
private suspend fun copyResponse(
    endpoint: URI,
    request: NativeStreamRequest,
    destination: File,
    validatorFile: File,
    offset: Long,
    validator: String?,
    progress: (Int?) -> Unit,
    open: (URL) -> HttpURLConnection,
    checkNetwork: () -> Unit,
): Boolean {
    coroutineContext.ensureActive()
    checkNetwork()
    val connection = if (endpoint.scheme == "http") {
        (request.trustedNetwork ?: throw IOException("Private network confirmation is required."))
            .openConnection(endpoint.toURL(), Proxy.NO_PROXY) as HttpURLConnection
    } else open(endpoint.toURL())
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 12_000
        connection.readTimeout = 12_000
        request.headers.forEach { (name, value) ->
            connection.setRequestProperty(name, value.toString(Charsets.UTF_8))
        }
        connection.setRequestProperty("Accept-Encoding", "identity")
        if (offset > 0) {
            connection.setRequestProperty("Range", "bytes=$offset-")
            connection.setRequestProperty("If-Range", checkNotNull(validator))
        }
        val responseValidator: String?
        val start: Long
        val total: Long
        val advertised = connection.contentLengthLong
        when (connection.responseCode) {
            HttpURLConnection.HTTP_OK -> {
                start = 0
                total = advertised
                responseValidator = resumeValidator(connection)
            }
            HttpURLConnection.HTTP_PARTIAL -> {
                if (offset == 0L) error("Unexpected partial response")
                val range = parseRange(connection.getHeaderField("Content-Range"), offset, advertised)
                    ?: return false
                val responseTag = connection.getHeaderField(
                    if (validator?.startsWith('"') == true) "ETag" else "Last-Modified",
                )
                if (responseTag != null && responseTag != validator) return false
                start = offset
                total = range
                responseValidator = validator
            }
            416 -> return false
            else -> error("Audio request failed")
        }
        val type = connection.contentType.orEmpty().substringBefore(';').trim().lowercase()
        check((type.startsWith("audio/") && !type.contains("mpegurl")) ||
            type in listOf("application/octet-stream", "application/ogg", "video/mp4"))
        check(connection.contentEncoding.isNullOrBlank() || connection.contentEncoding.equals("identity", true))
        check(total == -1L || total in 1..MAX_AUDIO_BYTES)
        if (start == 0L) {
            // Clear prior bytes before associating the new representation with this file.
            destination.outputStream().use {}
            if (responseValidator == null) check(validatorFile.delete() || !validatorFile.exists())
            else validatorFile.writeText(responseValidator)
        }
        var copied = start
        progress(percentage(copied, total))
        connection.inputStream.use { input ->
            java.io.FileOutputStream(destination, true).buffered().use { output ->
                val data = ByteArray(64 * 1024)
                var lastPercent = percentage(copied, total)
                while (true) {
                    coroutineContext.ensureActive()
                    checkNetwork()
                    val length = input.read(data)
                    if (length == -1) break
                    copied += length
                    check(copied <= MAX_AUDIO_BYTES && (total < 0 || copied <= total))
                    output.write(data, 0, length)
                    val percent = percentage(copied, total)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        progress(percent)
                    }
                }
            }
        }
        check(copied > 0 && (total < 0 || copied == total))
        return true
    } finally {
        connection.disconnect()
    }
}

private fun percentage(bytes: Long, total: Long): Int? =
    if (total > 0) (100 * bytes / total).toInt() else null

private fun isStrongEtag(value: String): Boolean =
    value.length in 2..1024 && value.first() == '"' && value.last() == '"' &&
        value.substring(1, value.lastIndex).none { it <= ' ' || it == '"' || it == '\u007f' }

private fun resumeValidator(connection: HttpURLConnection): String? {
    val etag = connection.getHeaderField("ETag")
    if (etag != null) return etag.takeIf(::isStrongEtag)
    val modified = connection.getHeaderField("Last-Modified") ?: return null
    val modifiedAt = parseHttpDate(modified) ?: return null
    val sentAt = parseHttpDate(connection.getHeaderField("Date")) ?: return null
    return modified.takeIf { sentAt - modifiedAt >= 60 }
}

private fun parseHttpDate(value: String?): Long? {
    if (value.isNullOrBlank() || !value.endsWith(" GMT")) return null
    return runCatching { ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull()
}

private fun parseRange(header: String?, offset: Long, length: Long): Long? {
    val match = contentRange.matchEntire(header.orEmpty()) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull() ?: return null
    return total.takeIf {
        start == offset && start <= end && end == total - 1 &&
            total in 1..MAX_AUDIO_BYTES && (length < 0 || length == total - start)
    }
}
