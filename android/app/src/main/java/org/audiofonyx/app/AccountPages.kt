package org.audiofonyx.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private enum class ProfilePage(@StringRes val title: Int, val icon: Int) {
    Password(R.string.srv_password_title, R.drawable.ic_lock),
    TwoStep(R.string.srv_two_factor_title, R.drawable.ic_shield),
    Sessions(R.string.srv_session_title, R.drawable.ic_grid),
    Tokens(R.string.srv_tokens_title, R.drawable.ic_phone),
    Subsonic(R.string.srv_credentials_title, R.drawable.ic_car_music),
}

/** A page inside the account or the administration, with its way back in the header. */
@Composable
internal fun InnerPage(title: String, parent: String, back: () -> Unit) {
    PageFrame(title, parent, back = back)
    BackHandler(onBack = back)
}

@Composable
internal fun ProfilePages(session: ServerSession) {
    var page by rememberSaveable(session.account.accountId) { mutableStateOf<ProfilePage?>(null) }
    val open = page
    if (open != null) InnerPage(uiText(open.title), uiText(R.string.srv_account_profile)) { page = null }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (open) {
            null -> ProfileHome(session) { session.touch(); page = it }
            ProfilePage.Password -> PasswordPage(session)
            ProfilePage.TwoStep -> TwoStepPage(session)
            ProfilePage.Sessions -> SessionsPage(session)
            ProfilePage.Tokens -> TokensPage(session)
            ProfilePage.Subsonic -> SubsonicPage(session)
        }
    }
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
private fun ProfileHome(session: ServerSession, open: (ProfilePage) -> Unit) {
    val context = LocalContext.current
    val work = rememberServerWork()
    val picture = serverData(session) {
        try {
            val bytes = session.bytes("auth/avatar")
            withContext(Dispatchers.Default) { listOfNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()) }
        } catch (none: ServerRefusal) {
            if (none.status == 404) emptyList() else throw none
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
    EndRow {
        if (face != null) TextButton(enabled = !work.busy, onClick = {
            work.run { session.change("DELETE", "auth/avatar"); picture.reload() }
        }) { Text(uiText(R.string.srv_avatar_remove)) }
        FilledTonalButton(enabled = !work.busy, onClick = {
            pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }) { Text(uiText(if (face == null) R.string.srv_avatar_add else R.string.srv_avatar_change)) }
    }
    PageHeading(uiText(R.string.srv_account_security))
    RowGroup { ProfilePage.entries.forEach { MenuRow(it.icon, uiText(it.title)) { open(it) } } }
    SettingHint(uiText(R.string.srv_app_web_only))
}

@Composable
private fun PasswordPage(session: ServerSession) {
    val current = rememberTextFieldState()
    val next = rememberTextFieldState()
    val again = rememberTextFieldState()
    val work = rememberServerWork()
    val different = again.text.isNotEmpty() && again.text.toString() != next.text.toString()
    PasswordField(current, uiText(R.string.srv_password_current), !work.busy)
    PasswordField(next, uiText(R.string.srv_password_next), !work.busy, fresh = true)
    SettingHint(uiText(R.string.srv_account_new_pass_min))
    PasswordField(again, uiText(R.string.srv_password_confirm), !work.busy, fresh = true)
    if (different) Notice(uiText(R.string.srv_password_mismatch), error = true)
    WorkNotice(work)
    EndRow {
        Button(enabled = !work.busy && current.text.isNotEmpty() && next.text.length >= 8 && again.text.isNotEmpty() && !different, onClick = {
            work.run(R.string.srv_password_updated) {
                session.change("POST", "auth/password", "current_password" to current.text.toString(), "new_password" to next.text.toString())
                listOf(current, next, again).forEach { it.edit { replace(0, length, "") } }
            }
        }) { Text(uiText(R.string.srv_password_update)) }
    }
}

@Composable
private fun CopyButton(label: String, value: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    TextButton(onClick = {
        val clip = ClipData.newPlainText(label, value)
        // Keep the value out of the preview Android shows after a copy.
        clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        scope.launch { clipboard.setClipEntry(ClipEntry(clip)) }
    }) { Text(label) }
}

@Composable
private fun SecretValue(value: String) {
    Surface(Modifier.fillMaxWidth(), shape = ButtonShape, color = strongCard()) {
        SelectionContainer { Text(value, Modifier.padding(14.dp), fontFamily = FontFamily.Monospace) }
    }
}

@Composable
private fun TwoStepPage(session: ServerSession) {
    val context = LocalContext.current
    val work = rememberServerWork()
    val status = serverData(session) { session.get("auth/status").getJSONObject("user").optBoolean("totp_enabled") }
    var setup by remember { mutableStateOf<JSONObject?>(null) }
    var code by remember { mutableStateOf("") }
    val password = rememberTextFieldState()
    Text(uiText(R.string.srv_two_factor_description), style = MaterialTheme.typography.bodyMedium)
    WithServerData(status) { enabled ->
        val pending = setup
        when {
            enabled -> {
                if (work.done == null) Notice(uiText(R.string.srv_two_factor_enabled))
                PasswordField(password, uiText(R.string.srv_two_factor_disable_password), !work.busy)
                EndRow {
                    FilledTonalButton(enabled = !work.busy && password.text.isNotEmpty(), onClick = {
                        work.run(R.string.srv_two_factor_disabled) {
                            session.change("POST", "auth/totp/disable", "password" to password.text.toString())
                            password.edit { replace(0, length, "") }
                            status.reload()
                        }
                    }) { Text(uiText(R.string.srv_app_turn_off)) }
                }
            }
            pending == null -> EndRow {
                Button(enabled = !work.busy, onClick = { work.run { setup = session.change("POST", "auth/totp/setup") } }) {
                    Text(uiText(R.string.srv_two_factor_enable))
                }
            }
            else -> {
                SettingHint(uiText(R.string.srv_two_factor_add_key))
                SecretValue(pending.text("secret"))
                EndRow {
                    CopyButton(uiText(R.string.srv_updates_copy), pending.text("secret"))
                    FilledTonalButton(onClick = {
                        // The key only leaves the app towards the authenticator the person chooses.
                        val link = pending.text("otpauth_uri").toUri()
                        if (link.scheme == "otpauth") work.run { context.startActivity(Intent(Intent.ACTION_VIEW, link)) }
                    }) { Text(uiText(R.string.srv_app_open_authenticator)) }
                }
                CodeField(code, !work.busy) { code = it }
                EndRow {
                    Button(enabled = !work.busy && code.length == 6, onClick = {
                        work.run(R.string.srv_two_factor_enabled) {
                            session.change("POST", "auth/totp/confirm", "code" to code)
                            setup = null
                            code = ""
                            status.reload()
                        }
                    }) { Text(uiText(R.string.srv_app_continue)) }
                }
            }
        }
    }
    WorkNotice(work)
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

@Composable
private fun SessionsPage(session: ServerSession) {
    val work = rememberServerWork()
    val rows = serverData(session) { session.get("auth/sessions").list("sessions") }
    var closing by remember { mutableStateOf<String?>(null) }
    WorkNotice(work)
    WithServerData(rows) { list ->
        RowGroup {
            list.forEach { item ->
                val mine = item.optBoolean("current")
                ServerRow(R.drawable.ic_grid, uiText(if (mine) R.string.srv_session_this else R.string.srv_session_other),
                    uiText(R.string.srv_session_dates, serverDate(item.text("created_at")), serverDate(item.text("expires_at")))) {
                    if (!mine) PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_account_sign_out), !work.busy) { closing = item.text("id") }
                }
            }
        }
        if (list.any { !it.optBoolean("current") }) EndRow {
            FilledTonalButton(enabled = !work.busy, onClick = { closing = "" }) { Text(uiText(R.string.srv_session_close_others)) }
        }
        SettingHint(uiText(R.string.srv_session_tokens_separate))
    }
    closing?.let { id ->
        ConfirmDialog(uiText(if (id.isEmpty()) R.string.srv_session_close_others else R.string.srv_account_sign_out),
            uiText(R.string.srv_app_close_sessions), uiText(R.string.srv_account_sign_out), close = { closing = null }) {
            work.run(R.string.srv_session_closed) {
                if (id.isEmpty()) session.change("POST", "auth/sessions/revoke-others") else session.change("DELETE", "auth/sessions/$id")
                rows.reload()
            }
        }
    }
}

@Composable
private fun TokensPage(session: ServerSession) {
    val work = rememberServerWork()
    val rows = serverData(session) { session.get("auth/tokens").list("tokens") }
    var removing by remember { mutableStateOf<String?>(null) }
    WorkNotice(work)
    WithServerData(rows) { list ->
        if (list.isEmpty()) Notice(uiText(R.string.srv_tokens_empty)) else RowGroup {
            list.forEach { item ->
                val used = item.text("last_used_at")
                val end = item.text("expires_at")
                ServerRow(R.drawable.ic_phone, item.text("label").ifBlank { uiText(R.string.srv_tokens_untitled) },
                    if (used.isEmpty()) "" else uiText(R.string.srv_passkeys_last_used, serverDate(used)),
                    if (end.isEmpty()) uiText(R.string.srv_credentials_no_expiry) else uiText(R.string.srv_credentials_expires_on, serverDate(end))) {
                    PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_tokens_revoke_title), !work.busy) { removing = item.text("id") }
                }
            }
        }
        SettingHint(uiText(R.string.srv_app_token_hint))
    }
    removing?.let { id ->
        ConfirmDialog(uiText(R.string.srv_tokens_revoke_title), uiText(R.string.srv_tokens_revoke_prompt),
            uiText(R.string.srv_tokens_revoke_title), close = { removing = null }) {
            work.run(R.string.srv_tokens_revoked) { session.change("DELETE", "auth/tokens/$id"); rows.reload() }
        }
    }
}

@Composable
private fun SubsonicPage(session: ServerSession) {
    val work = rememberServerWork()
    val rows = serverData(session) { session.get("auth/subsonic-credentials").list("credentials") }
    val access = rememberTextFieldState().let { remember { Reauthentication(it) } }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var needsCode by remember { mutableStateOf(false) }
    var issued by remember { mutableStateOf<Pair<String, String>?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    Text(uiText(R.string.srv_credentials_help), style = MaterialTheme.typography.bodyMedium)
    WorkNotice(work)
    issued?.let { (user, secret) ->
        Notice(uiText(R.string.srv_credentials_copy_once))
        SecretValue(user)
        SecretValue(secret)
        EndRow {
            CopyButton(uiText(R.string.srv_credentials_copy_username), user)
            CopyButton(uiText(R.string.srv_credentials_copy_password), secret)
        }
    }
    WithServerData(rows) { list ->
        if (list.isEmpty()) Notice(uiText(R.string.srv_credentials_empty)) else RowGroup {
            list.forEach { item ->
                ServerRow(R.drawable.ic_car_music, item.text("label"), item.text("username"), serverDate(item.text("created_at"))) {
                    PlayerAction(R.drawable.ic_clear, uiText(R.string.srv_credentials_revoke_title), !work.busy) { removing = item.text("id") }
                }
            }
        }
        if (!creating) EndRow { Button(onClick = { creating = true; issued = null }) { Text(uiText(R.string.srv_credentials_create)) } }
        else {
            OutlinedTextField(name, { name = it.take(80) }, enabled = !work.busy, singleLine = true,
                label = { Text(uiText(R.string.srv_credentials_device_name)) }, modifier = Modifier.fillMaxWidth())
            PasswordField(access.password, uiText(R.string.connect_password), !work.busy)
            if (needsCode) CodeField(access.code, !work.busy) { access.code = it }
            EndRow {
                TextButton(enabled = !work.busy, onClick = { creating = false }) { Text(uiText(R.string.ui_cancel)) }
                Button(enabled = !work.busy && name.isNotBlank() && access.ready, onClick = {
                    work.run {
                        val made = try {
                            session.change("POST", "auth/subsonic-credentials", "label" to name.trim(), *access.fields())
                        } catch (refusal: ServerRefusal) {
                            if (refusal.code == "totp_required") needsCode = true
                            throw refusal
                        }
                        issued = made.getJSONObject("credential").text("username") to made.text("password")
                        creating = false
                        name = ""
                        access.code = ""
                        access.password.edit { replace(0, length, "") }
                        rows.reload()
                    }
                }) { Text(uiText(R.string.srv_credentials_create)) }
            }
        }
    }
    removing?.let { id ->
        ConfirmDialog(uiText(R.string.srv_credentials_revoke_title), uiText(R.string.srv_credentials_revoke_prompt),
            uiText(R.string.srv_credentials_revoke_title), close = { removing = null }) {
            work.run(R.string.srv_credentials_revoked) { session.change("DELETE", "auth/subsonic-credentials/$id"); rows.reload() }
        }
    }
}
