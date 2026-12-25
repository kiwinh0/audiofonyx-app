package org.audiofonyx.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProfilePages(app: AudiofonyxApplication, account: SavedAudioAccount) {
    val device = remember(account) { app.deviceSession(account) }
        ?: return Notice(uiText(R.string.connect_unreachable), error = true)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) { ProfileHome(device) }
}

private const val PICTURE_SIDE = 512

/** Small and always a JPEG, whatever the phone's gallery hands over. */
private fun readPicture(context: Context, uri: Uri): ByteArray {
    val picture = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > PICTURE_SIDE) decoder.setTargetSize(
                (info.size.width * PICTURE_SIDE / largest).coerceAtLeast(1), (info.size.height * PICTURE_SIDE / largest).coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        fun <T> stream(read: (java.io.InputStream) -> T) = checkNotNull(context.contentResolver.openInputStream(uri)).use(read)
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        stream { BitmapFactory.decodeStream(it, null, options) }
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > PICTURE_SIDE * 2) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        checkNotNull(stream { BitmapFactory.decodeStream(it, null, options) })
    }
    return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}

@Composable
private fun ProfileHome(session: ServerSession) {
    val context = LocalContext.current
    val work = rememberServerWork()
    val picture = serverData(session) {
        try {
            val bytes = session.bytes("auth/avatar")
            withContext(Dispatchers.Default) { listOfNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()) }
        } catch (none: ServerRefusal) {
            // A server older than the app keeps the picture from the token.
            when (none.status) {
                404 -> emptyList()
                403 -> null
                else -> throw none
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) work.run {
            val bytes = try {
                withContext(Dispatchers.IO) { readPicture(context, uri) }
            } catch (_: Exception) {
                throw ServerRefusal(400, "invalid_avatar")
            }
            session.upload("auth/avatar", "image/jpeg", bytes)
            picture.reload()
        }
    }
    val face = picture.value?.firstOrNull()
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (face != null) CoverPicture(face, R.drawable.ic_person, Modifier.size(84.dp).clip(TileShape))
        else Avatar(session.account, 84)
        Column(Modifier.weight(1f)) {
            Text(session.username, style = MaterialTheme.typography.headlineSmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(uiText(if (session.admin) R.string.srv_account_admin_role else R.string.srv_account_user_role),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
    }
    WorkNotice(work)
    if (picture.value != null) EndRow {
        if (face != null) TextButton(enabled = !work.busy, onClick = {
            work.run { session.delete("auth/avatar"); picture.reload() }
        }) { Text(uiText(R.string.srv_avatar_remove)) }
        FilledTonalButton(enabled = !work.busy, onClick = {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text(uiText(if (face == null) R.string.srv_avatar_add else R.string.srv_avatar_change)) }
    }
    // The app is for listening: the security of the account is managed on the web.
    SettingHint(uiText(R.string.srv_app_web_only))
}

@Composable
internal fun ServerRow(icon: Int, title: String, detail: String, extra: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.groupedRow().heightIn(min = 58.dp).padding(start = 14.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
        IconTile(icon)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            listOfNotNull(detail, extra).filter(String::isNotBlank).forEach {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        action?.invoke()
    }
}
