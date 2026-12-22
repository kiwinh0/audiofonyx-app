package org.audiofonyx.app.playback

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiLyricLine
import org.audiofonyx.core.FfiTrack
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

internal data class ListeningEntry(val track: FfiTrack, val playedAt: Long, val serverEntryId: Long? = null)

internal class LocalListening(context: Context) {
    private val preferences = context.getSharedPreferences("audiofonyx.history.v1", Context.MODE_PRIVATE)
    private val changes = MutableStateFlow(0)
    val version = changes.asStateFlow()

    fun history(account: SavedAudioAccount): List<ListeningEntry> {
        val records = runCatching { JSONArray(preferences.getString(key(account), "[]")) }.getOrNull()
            ?: return emptyList()
        return (0 until records.length()).mapNotNull { index ->
            runCatching {
                val entry = records.getJSONObject(index)
                ListeningEntry(trackFromJson(account, entry.getJSONObject("track")), entry.getLong("playedAt"))
            }.getOrNull()
        }
    }

    @Synchronized
    fun record(account: SavedAudioAccount, track: FfiTrack, playedAt: Long) {
        if (!account.owns(track)) return
        val entries = history(account).take(199)
        val rows = JSONArray()
        (listOf(ListeningEntry(track, playedAt)) + entries).forEach {
            rows.put(JSONObject().put("track", trackJson(it.track)).put("playedAt", it.playedAt))
        }
        preferences.edit { putString(key(account), rows.toString()) }
        changes.update { it + 1 }
    }

    @Synchronized
    fun clear(account: SavedAudioAccount) {
        preferences.edit { remove(key(account)) }
        changes.update { it + 1 }
    }

    private fun key(account: SavedAudioAccount) = "${account.provider}:${account.serverId}:${account.accountId}"
}

internal class DownloadFiles(context: Context) {
    private val root = File(context.filesDir, "audiofonyx-downloads")

    fun directory(account: SavedAudioAccount): File =
        File(root, key("${account.provider}\u0000${account.serverId}\u0000${account.accountId}"))

    fun trackDirectory(account: SavedAudioAccount, track: FfiTrack): File {
        require(account.owns(track))
        return File(directory(account), key(track.id))
    }

    fun audio(account: SavedAudioAccount, track: FfiTrack): File? {
        val folder = trackDirectory(account, track)
        return File(folder, "audio").takeIf { it.isFile && it.length() > 0 && File(folder, "track.json").isFile }
    }

    fun savedLyrics(account: SavedAudioAccount, track: FfiTrack): List<FfiLyricLine>? {
        val folder = audio(account, track)?.parentFile ?: return null
        val file = File(folder, "lyrics.json")
        if (!file.isFile) return null
        return runCatching {
            val rows = JSONArray(file.readText())
            List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                FfiLyricLine(row.getString("text"), row.optString("ms").toULongOrNull())
            }.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun saveLyrics(account: SavedAudioAccount, track: FfiTrack, lines: List<FfiLyricLine>) {
        if (lines.isEmpty()) return
        val folder = audio(account, track)?.parentFile ?: return
        val rows = JSONArray()
        for (line in lines) {
            rows.put(JSONObject().put("text", line.text).put("ms", line.startMs?.toString()))
        }
        writeSidecar(folder, "lyrics.json", rows.toString())
    }

    private fun writeSidecar(folder: File, name: String, data: String) {
        // Never recreate a download removed while the request was in flight.
        val temporary = File.createTempFile(name, ".tmp", folder)
        try {
            temporary.writeText(data)
            check(temporary.renameTo(File(folder, name)))
        } finally {
            temporary.delete()
        }
    }

    fun hasTracks(account: SavedAudioAccount): Boolean = completeTracks(account).any()

    fun tracks(account: SavedAudioAccount): List<FfiTrack> =
        completeTracks(account).sortedBy { it.title.lowercase() }.toList()

    fun inventory(account: SavedAudioAccount): DownloadInventory {
        val saved = mutableListOf<Pair<FfiTrack, Long>>()
        val pending = mutableListOf<FfiTrack>()
        val partials = mutableMapOf<String, PartialDownload>()
        var used = 0L
        var partial = 0L
        for (folder in directory(account).listFiles().orEmpty()) {
            if (!folder.isDirectory) {
                if (folder.isFile) used += folder.length()
                continue
            }
            var bytes = 0L
            var completeBytes = 0L
            for (file in folder.listFiles().orEmpty()) {
                if (!file.isFile) continue
                val size = file.length()
                used += size
                if (file.name == "audio.part") bytes = size
                if (file.name == "audio") completeBytes = size
            }
            partial += bytes
            val track = readTrack(account, folder) ?: continue
            if (completeBytes > 0) saved.add(track to completeBytes) else {
                pending.add(track)
                if (bytes > 0) partials[track.id] = PartialDownload(bytes, savedQuality(folder))
            }
        }
        saved.sortBy { it.first.title.lowercase() }
        pending.sortBy { it.title.lowercase() }
        val space = DownloadSpace(used, saved.sumOf { it.second }, partial, root.parentFile?.usableSpace ?: 0L)
        return DownloadInventory(saved, pending, partials, space)
    }

    @Synchronized
    fun refreshOrder(account: SavedAudioAccount, track: FfiTrack): Boolean {
        if (!account.owns(track) || (track.trackNumber == null && track.discNumber == null)) return false
        val folder = trackDirectory(account, track)
        val metadata = File(folder, "track.json")
        val temporary = File(folder, "order.tmp")
        return runCatching {
            val row = JSONObject(metadata.readText())
            if (row.getString("id") != track.id) return false
            var changed = false
            fun update(field: String, value: UInt?) {
                if (value != null && value > 0u && row.optLong(field) != value.toLong()) {
                    row.put(field, value.toLong())
                    changed = true
                }
            }
            update("trackNumber", track.trackNumber)
            update("discNumber", track.discNumber)
            if (!changed) return false
            temporary.writeText(row.toString())
            temporary.renameTo(metadata)
        }.getOrDefault(false)
    }

    @Synchronized
    fun markPending(account: SavedAudioAccount, track: FfiTrack) {
        val folder = trackDirectory(account, track)
        check(folder.isDirectory || folder.mkdirs())
        val metadata = File(folder, "track.json")
        if (metadata.isFile) {
            refreshOrder(account, track)
            return
        }
        val temporary = File(folder, "track.json.tmp")
        try {
            temporary.writeText(trackJson(track).toString())
            check(temporary.renameTo(metadata))
        } finally {
            temporary.delete()
        }
    }

    private fun completeTracks(account: SavedAudioAccount): Sequence<FfiTrack> =
        directory(account).listFiles().orEmpty().asSequence().filter { it.isDirectory }
            .mapNotNull { readTrack(account, it) }.filter { audio(account, it) != null }

    private fun readTrack(account: SavedAudioAccount, folder: File): FfiTrack? = runCatching {
        trackFromJson(account, JSONObject(File(folder, "track.json").readText()))
            .takeIf { trackDirectory(account, it) == folder }
    }.getOrNull()

    private fun key(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
}


internal fun savedQuality(folder: File): DownloadQuality? = runCatching {
    DownloadQuality.valueOf(File(folder, "audio.quality").readText().trim())
}.getOrNull()

internal data class PartialDownload(val bytes: Long, val quality: DownloadQuality?)

internal data class DownloadInventory(
    val saved: List<Pair<FfiTrack, Long>>,
    val pending: List<FfiTrack>,
    val partials: Map<String, PartialDownload>,
    val space: DownloadSpace,
)

internal data class DownloadSpace(val used: Long, val complete: Long, val partial: Long, val available: Long)
