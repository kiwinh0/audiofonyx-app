package org.audiofonyx.app.playback

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.audiofonyx.app.artistMonogram
import org.audiofonyx.app.AudiofonyxApplication
import org.audiofonyx.app.R
import org.audiofonyx.app.SavedAudioAccount
import org.audiofonyx.core.FfiMusicCollection

internal enum class CarArtKind(val placeholder: Int) {
    Album(R.drawable.ic_library), Artist(R.drawable.ic_car_artist),
    Playlist(R.drawable.ic_car_playlist), Track(R.drawable.ic_car_music),
}

internal fun FfiMusicCollection.artKind(): CarArtKind = when (this) {
    FfiMusicCollection.ARTIST -> CarArtKind.Artist
    FfiMusicCollection.ALBUM -> CarArtKind.Album
    FfiMusicCollection.PLAYLIST -> CarArtKind.Playlist
}

internal class CarArtwork(private val app: AudiofonyxApplication) {
    private data class ImageKey(val account: SavedAudioAccount, val kind: CarArtKind, val item: String, val name: String?, val cacheOnly: Boolean)

    private val keys = LruCache<String, ImageKey>(4_096)
    private val images = object : LruCache<String, ByteArray>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }
    private val missing = LruCache<String, Long>(512)
    private val placeholders = LruCache<CarArtKind, ByteArray>(CarArtKind.entries.size)
    private val requests = Semaphore(4)

    fun uri(account: SavedAudioAccount, kind: CarArtKind, id: String, name: String? = null, cacheOnly: Boolean = false): Uri {
        val revision = when (kind) {
            CarArtKind.Playlist -> app.playlistRevision.value.toString()
            CarArtKind.Artist -> "3:${app.state().libraryRevision}:${app.directoryRevision.value}"
            else -> "0"
        }
        val key = ImageKey(account, kind, id, name, cacheOnly)
        val signature = "${account.provider}\u0000${account.serverId}\u0000${account.accountId}\u0000${kind.name}\u0000$id\u0000$revision" + if (cacheOnly) "\u0000local" else ""
        val token = UUID.nameUUIDFromBytes(signature.toByteArray()).toString()
        keys.put(token, key)
        return root().buildUpon().appendPath(token).build()
    }

    fun forget(account: SavedAudioAccount) {
        keys.snapshot().forEach { (token, key) ->
            if (key.account.accountId == account.accountId && key.account.serverId == account.serverId) {
                keys.remove(token)
                images.remove(token)
                missing.remove(token)
            }
        }
    }

    private fun root(): Uri =
        Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT).authority("${app.packageName}.artwork").build()

    fun grantTo(packageName: String) {
        app.grantUriPermission(packageName, root(), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
    }

    fun canRead(token: String): Boolean = keys.get(token)?.let { it.account == app.state().account } == true

    suspend fun bytes(token: String): ByteArray? {
        val key = keys.get(token) ?: return null
        if (app.state().account != key.account) return null
        images.get(token)?.let { return it }
        val image = if (app.state().offlineOnly || (missing.get(token) ?: 0L) <= System.currentTimeMillis()) {
            withTimeoutOrNull(5_000) {
                requests.withPermit {
                    if (app.state().account != key.account) return@withPermit null
                    images.get(token) ?: try {
                        val fetched = app.carArtworkBytes(key.account, key.kind, key.item, key.name, key.cacheOnly)?.let(::thumbnail)
                        if (keys.get(token) != key || app.state().account != key.account) return@withPermit null
                        if (fetched != null) images.put(token, fetched)
                        else if (!app.state().offlineOnly) missing.put(token, System.currentTimeMillis() + 60_000)
                        fetched
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }
        } else null
        if (app.state().account != key.account) return null
        if (image != null) return image
        if (key.kind == CarArtKind.Artist && !key.name.isNullOrBlank()) return artistMonogram(key.name)
        return placeholders.get(key.kind) ?: placeholder(key.kind).also { placeholders.put(key.kind, it) }
    }

    private fun thumbnail(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192) return null
        val options = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 400) options.inSampleSize *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        return encode(bitmap)
    }

    private fun placeholder(kind: CarArtKind): ByteArray {
        val bitmap = createBitmap(192, 192)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(38, 44, 58))
        app.getDrawable(kind.placeholder)?.mutate()?.apply {
            setBounds(60, 60, 132, 132)
            draw(canvas)
        }
        return encode(bitmap)
    }

    private fun encode(bitmap: Bitmap): ByteArray = try {
        ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
    } finally {
        bitmap.recycle()
    }
}

class CarArtworkProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri) = "image/png"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException()
        val app = context.applicationContext as AudiofonyxApplication
        val token = uri.pathSegments.singleOrNull() ?: throw FileNotFoundException()
        if (mode != "r" || !app.carArtwork.canRead(token)) throw FileNotFoundException()
        return openPipeHelper(uri, "image/png", null, token) { pipe, _, _, _, key ->
            ParcelFileDescriptor.AutoCloseOutputStream(pipe).use { output ->
                if (key == null) return@use
                val bytes = runBlocking(Dispatchers.IO) { app.carArtwork.bytes(key) }
                if (bytes != null) runCatching { output.write(bytes) }
            }
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

}
