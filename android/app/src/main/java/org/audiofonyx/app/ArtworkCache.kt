package org.audiofonyx.app

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun hash(value: String) = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { it.toInt().and(255).toString(16).padStart(2, '0') }

internal fun SavedAudioAccount.cacheKey() = hash("$provider\u0000$serverId\u0000$accountId")

internal class ArtworkCache(private val root: File) {
    private val lifetime = TimeUnit.DAYS.toMillis(7)
    private val budget = 96L * 1024 * 1024
    private val maxFile = 8L * 1024 * 1024
    private val locks = Array(16) { kotlinx.coroutines.sync.Mutex() }
    private var pendingBytes = budget
    @Volatile private var portraitRefresh: Pair<String, Long>? = null

    fun refreshPortraits(account: SavedAudioAccount) {
        portraitRefresh = account.cacheKey() to System.currentTimeMillis()
    }
    @Volatile private var generation = 0L

    private fun folder(account: SavedAudioAccount) = root.resolve(account.cacheKey())

    suspend fun clear(account: SavedAudioAccount) = withContext(Dispatchers.IO) {
        synchronized(this@ArtworkCache) {
            generation++
            folder(account).deleteRecursively()
        }
    }

    // Downloads store display names while remote images use server IDs. Store
    // only a digest pointing to the existing file. Ambiguous names have no link.
    private val digestPattern = Regex("[0-9a-f]{64}")

    private fun linkedDigest(alias: File): String? = try {
        if (alias.length() == 64L) alias.readText().takeIf(digestPattern::matches) else null
    } catch (_: IOException) { null }

    @Synchronized
    private fun rememberPortrait(alias: File, file: File, started: Long, ambiguous: Boolean) {
        if (generation != started) return
        val existing = linkedDigest(alias)
        if (alias.exists() && existing == null) return
        if (!ambiguous && existing == file.name) return
        val target = if (ambiguous || existing != null) "?" else file.name
        try {
            store(alias, target.toByteArray(), started)
        } catch (_: IOException) {
            // The original ID and image remain usable if an alias cannot be written.
        }
    }

    suspend fun load(
        account: SavedAudioAccount, key: String, offline: Boolean,
        portraitName: String? = null, ambiguous: Boolean = false, fetch: suspend () -> ByteArray?,
    ) = withContext(Dispatchers.IO) {
        val started = generation
        val folder = folder(account)
        val alias = portraitName?.trim()?.takeIf(String::isNotEmpty)?.let {
            folder.resolve(hash(it.lowercase()) + ".photo")
        }
        val digest = if (offline && alias != null) linkedDigest(alias) ?: return@withContext null else hash(key)
        val file = folder.resolve(digest)
        val lock = locks[file.hashCode().and(locks.lastIndex)]
        lock.lock()
        try {
            val modified = file.lastModified()
            val age = System.currentTimeMillis() - modified
            val cached = try {
                if (file.length() in 1..maxFile) file.readBytes() else null
            } catch (_: IOException) { null }
            if (offline) return@withContext cached
            if (alias != null && (ambiguous || cached != null)) rememberPortrait(alias, file, started, ambiguous)
            val refresh = portraitRefresh
            val stalePortrait = key.startsWith("ArtistPhoto:") && refresh != null &&
                refresh.first == folder.name && modified < refresh.second
            if (cached != null && !stalePortrait && age in 0 until lifetime) return@withContext cached
            val bytes = try {
                fetch()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) { null }
            if (bytes == null || bytes.isEmpty()) return@withContext cached
            if (bytes.size <= maxFile) try {
                store(file, bytes, started)
                if (alias != null) rememberPortrait(alias, file, started, ambiguous)
            } catch (_: IOException) {
                // A full cache must not prevent displaying the network response.
            }
            bytes
        } finally {
            lock.unlock()
        }
    }

    @Synchronized
    private fun store(file: File, bytes: ByteArray, started: Long) {
        if (generation != started) return
        val directory = file.parentFile ?: return
        directory.mkdirs()
        val temp = File.createTempFile("art", ".tmp", directory)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) return
        } finally {
            temp.delete()
        }
        pendingBytes += bytes.size
        if (pendingBytes < maxFile) return
        pendingBytes = 0
        var total = 0L
        root.walkTopDown().filter { it.isFile }.sortedByDescending { it.lastModified() }.forEach {
            total += it.length()
            if (total > budget) it.delete()
        }
    }
}
