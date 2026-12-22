package org.audiofonyx.app.playback

import androidx.core.net.toUri
import android.net.Uri
import android.net.Network
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/** Local, in-process handoff for a previously prepared provider stream. */
class NativeStreamRequest(
    val uri: String, val headers: Map<String, ByteArray>, internal val rejectRedirects: Boolean = false,
    internal val trustedNetwork: Network? = null,
    internal val seekableMp3: Boolean = false,
) {
    @Volatile internal var totalBytes: Long? = null
    @Volatile internal var representationTag: String? = null

    internal fun quality(durationMs: Long): String? {
        val bytes = totalBytes ?: return null
        if (durationMs <= 0) return null
        val kbps = kotlin.math.round(bytes * 8.0 / durationMs).toLong()
        return if (kbps > 0) "≈$kbps kbps" else null
    }

    override fun toString(): String = "NativeStreamRequest(uri=[redacted], headers=[redacted])"
}

fun interface NativeStreamRequestLookup {
    /** Must be a local lookup only: no network request and no logging. */
    fun get(streamId: String): NativeStreamRequest?
}

/** Process-local bridge populated by the active account's Rust catalog handle. */
object PreparedStreamRegistry : NativeStreamRequestLookup {
    private val requests = ConcurrentHashMap<String, NativeStreamRequest>()

    fun put(streamId: String, request: NativeStreamRequest) {
        require(streamId.isNotBlank())
        requests[streamId] = request
    }

    fun remove(streamId: String) {
        requests.remove(streamId)?.headers?.values?.forEach { it.fill(0) }
    }

    fun clear() {
        requests.values.forEach { request -> request.headers.values.forEach { it.fill(0) } }
        requests.clear()
    }

    override fun get(streamId: String): NativeStreamRequest? = requests[streamId]
}

/**
 * Rewrites only the opaque Audiofonyx scheme before the HTTP source opens it.
 * Position, range, method, body, cache key and flags remain on the DataSpec.
 */
@UnstableApi
class AudiofonyxStreamDataSource(
    upstream: DataSource.Factory,
    private val lookup: NativeStreamRequestLookup,
) : DataSource.Factory {
    private val resolver = ResolvingDataSource.Resolver { original ->
        val uri = original.uri
        if (uri.scheme != STREAM_SCHEME) {
            original
        } else {
            val id = uri.host?.takeIf(String::isNotBlank)
                ?: throw IOException("Prepared audio stream identifier is invalid.")
            val request = lookup.get(id)
                ?: throw IOException("Prepared audio stream is no longer available.")
            val resolvedUri = try {
                val parsed = URI(request.uri)
                if ((parsed.scheme != "http" && parsed.scheme != "https") || parsed.host.isNullOrBlank()
                    || parsed.rawUserInfo != null || parsed.rawFragment != null
                ) {
                    throw IOException("Prepared audio stream endpoint is invalid.")
                }
                request.uri.toUri()
            } catch (_: Exception) {
                throw IOException("Prepared audio stream endpoint is invalid.")
            }

            val headers = LinkedHashMap(original.httpRequestHeaders)
            if (request.rejectRedirects) {
                // Keep native credentials in the registry, not in Media3's request metadata.
                headers.keys.removeAll { it.equals("Authorization", ignoreCase = true) }
                headers["X-AudioFonyx-Direct"] = id
            } else {
                request.headers.forEach { (name, value) ->
                    headers.keys.removeAll { it.equals(name, ignoreCase = true) }
                    headers[name] = value.toString(Charsets.UTF_8)
                }
            }
            original.buildUpon()
                .setUri(resolvedUri)
                .setHttpRequestHeaders(headers)
                .build()
        }
    }
    private val delegate = ResolvingDataSource.Factory(
        DataSource.Factory { RedirectPolicySource(upstream.createDataSource(), lookup) }, resolver,
    )

    private class RedirectPolicySource(
        private val fallback: DataSource,
        lookup: NativeStreamRequestLookup,
    ) : DataSource {
        private val direct = DirectAudioFonyxSource(lookup)
        private var selected: DataSource? = null

        override fun addTransferListener(listener: TransferListener) {
            direct.addTransferListener(listener)
            fallback.addTransferListener(listener)
        }

        override fun open(dataSpec: DataSpec): Long {
            check(selected == null)
            val native = dataSpec.httpRequestHeaders.keys.any { it.equals("X-AudioFonyx-Direct", ignoreCase = true) }
            val source = if (native) direct else fallback
            selected = source
            return source.open(dataSpec)
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(selected).read(buffer, offset, length)
        override fun getUri(): Uri? = selected?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = selected?.responseHeaders.orEmpty()
        override fun close() {
            val source = selected
            selected = null
            source?.close()
        }
    }

    override fun createDataSource(): DataSource {
        val source = delegate.createDataSource()
        return object : DataSource by source {
            override fun open(dataSpec: DataSpec): Long {
                val length = source.open(dataSpec)
                val uri = dataSpec.uri
                if (uri.scheme != STREAM_SCHEME) return length
                val request = uri.host?.let(lookup::get) ?: return length
                val headers = source.responseHeaders
                fun header(name: String) = headers.entries.firstOrNull {
                    it.key.equals(name, ignoreCase = true)
                }?.value?.firstOrNull()
                // A range length alone describes a fragment, never the entire recording.
                val range = header("Content-Range")
                val total = if (range != null) range.substringAfterLast('/').toLongOrNull()
                    else length.takeIf { dataSpec.position == 0L && dataSpec.length < 0 }
                if (total != null && total > 0) request.totalBytes = total
                return length
            }
        }
    }

    companion object {
        const val STREAM_SCHEME = "audiofonyx-stream"
    }
}

internal class SeekableMp3Unavailable : IOException()

private fun NativeStreamRequest.directConnection(): HttpURLConnection {
    val parsed = URI(uri)
    require(parsed.scheme == "https" || parsed.scheme == "http")
    require(!parsed.host.isNullOrBlank() && parsed.rawUserInfo == null && parsed.rawFragment == null)
    val url = parsed.toURL()
    val connection = if (parsed.scheme == "http") {
        (trustedNetwork ?: throw IOException("Private network confirmation is required.")).openConnection(url, Proxy.NO_PROXY)
    } else url.openConnection(Proxy.NO_PROXY)
    return (connection as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 12_000
        readTimeout = if (seekableMp3) 52_000 else 20_000
        setRequestProperty("Accept-Encoding", "identity")
    }
}

internal fun NativeStreamRequest.readBoundedArtwork(): ByteArray? {
    val connection = directConnection()
    return try {
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value.toString(Charsets.UTF_8)) }
        val limit = 4 * 1024 * 1024
        if (connection.responseCode != 200 || connection.contentLengthLong > limit ||
            !connection.contentType.orEmpty().startsWith("image/", ignoreCase = true)
        ) return null
        connection.inputStream.use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (output.size() + count > limit) return null
                output.write(buffer, 0, count)
            }
            output.toByteArray().takeIf(ByteArray::isNotEmpty)
        }
    } finally {
        connection.disconnect()
    }
}

/** Media3 source for bearer-authenticated native requests; never follows redirects. */
@UnstableApi
private class DirectAudioFonyxSource(private val lookup: NativeStreamRequestLookup) : BaseDataSource(true) {
    private var requestId: String? = null
    private var connection: HttpURLConnection? = null
    private var stream: InputStream? = null
    private var currentUri: Uri? = null
    private var remaining = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        check(connection == null)
        transferInitializing(dataSpec)
        try {
            val id = dataSpec.httpRequestHeaders["X-AudioFonyx-Direct"]
                ?: throw IOException("Native media request has no active account.")
            val request = lookup.get(id)?.takeIf { it.rejectRedirects && it.uri == dataSpec.uri.toString() }
                ?: throw IOException("Native media request was cancelled.")
            requestId = id
            val candidate = request.directConnection()
            connection = candidate
            if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) throw IOException("Unsupported media request.")
            request.headers.forEach { (name, value) ->
                if (!name.equals("Range", true) && !name.equals("Accept-Encoding", true)) {
                    candidate.setRequestProperty(name, value.toString(Charsets.UTF_8))
                }
            }
            if (dataSpec.position > 0L || dataSpec.length >= 0L) {
                val end = if (dataSpec.length < 0L) "" else Math.addExact(dataSpec.position, dataSpec.length - 1).toString()
                candidate.setRequestProperty("Range", "bytes=${dataSpec.position}-$end")
                if (request.seekableMp3) request.representationTag?.let { candidate.setRequestProperty("If-Range", it) }
            }
            val response = candidate.responseCode
            if (response !in setOf(200, 206) || (dataSpec.position > 0L && response != 206)) {
                if (request.seekableMp3 && (response in setOf(422, 503) ||
                        (response == 200 && dataSpec.position > 0L))) throw SeekableMp3Unavailable()
                throw IOException("AudioFonyx rejected the media request (HTTP $response).")
            }
            val length = candidate.contentLengthLong
            if (lookup.get(id) !== request) throw IOException("Native media request was cancelled.")
            if (request.seekableMp3) {
                val tag = seekableMp3Tag(response, dataSpec.position, length, candidate.contentType,
                    candidate.getHeaderField("Content-Range"), candidate.getHeaderField("ETag"))
                    ?: throw SeekableMp3Unavailable()
                synchronized(request) {
                    if (request.representationTag?.let { it != tag } == true) throw SeekableMp3Unavailable()
                    request.representationTag = tag
                }
            }
            if (response == 206) {
                val range = candidate.getHeaderField("Content-Range").orEmpty()
                if (range.substringAfter("bytes ", "").substringBefore('-').toLongOrNull() != dataSpec.position) {
                    throw IOException("AudioFonyx returned a different byte range.")
                }
            }
            if (lookup.get(id) !== request) throw IOException("Native media request was cancelled.")
            remaining = if (dataSpec.length >= 0L && length >= 0L) minOf(dataSpec.length, length)
                else if (dataSpec.length >= 0L) dataSpec.length else length
            stream = candidate.inputStream
            currentUri = dataSpec.uri
            opened = true
            transferStarted(dataSpec)
            return remaining
        } catch (failure: SeekableMp3Unavailable) {
            close()
            throw failure
        } catch (_: IOException) {
            close()
            throw IOException("Could not open AudioFonyx audio.")
        } catch (failure: Exception) {
            close()
            throw failure
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (requestId?.let(lookup::get) == null) throw IOException("Native media request was cancelled.")
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val reader = checkNotNull(stream)
        val count = reader.read(buffer, offset, if (remaining < 0L) length else minOf(length.toLong(), remaining).toInt())
        if (count < 0) {
            if (remaining > 0L) throw IOException("AudioFonyx ended the media response early.")
            return C.RESULT_END_OF_INPUT
        }
        if (remaining >= 0L) remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        connection?.headerFields.orEmpty().entries.mapNotNull { (name, values) ->
            name?.let { it to values.orEmpty() }
        }.toMap()

    override fun close() {
        try {
            stream?.close()
        } finally {
            stream = null
            connection?.disconnect()
            connection = null
            currentUri = null
            requestId = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
