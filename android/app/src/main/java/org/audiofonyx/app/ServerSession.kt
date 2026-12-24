package org.audiofonyx.app

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiAccountSession
import org.json.JSONArray
import org.json.JSONObject

/** The server answered no, and why. */
internal class ServerRefusal(val status: Int, val code: String) : Exception(code)

/**
 * What the account and administration pages use to talk to the server. It is opened with the
 * password and lives in memory: the token saved on the phone still only reaches the music.
 */
internal class ServerSession(
    val account: SavedAudioAccount, private val link: FfiAccountSession, private val lost: (ServerSession) -> Unit,
) {
    val admin = link.role() == "admin"
    val username: String = link.username()
    private var used = SystemClock.elapsedRealtime()

    val idle: Boolean get() = SystemClock.elapsedRealtime() - used > IDLE_LIMIT

    private suspend fun send(method: String, path: String, type: String, body: ByteArray): ByteArray {
        val reply = link.call(method, path, type, body)
        val status = reply.status.toInt()
        if (status in 200..299) return reply.body
        if (status == 401 && reply.code in SIGNED_OUT) lost(this)
        throw ServerRefusal(status, reply.code)
    }

    /** Something the person did, as opposed to a page refreshing itself. */
    fun touch() {
        used = SystemClock.elapsedRealtime()
    }

    suspend fun get(path: String): JSONObject = parse(send("GET", path, "", ByteArray(0)))

    suspend fun bytes(path: String): ByteArray = send("GET", path, "", ByteArray(0))

    suspend fun change(method: String, path: String, vararg fields: Pair<String, Any?>): JSONObject {
        touch()
        return parse(send(method, path, "application/json", JSONObject(fields.toMap()).toString().toByteArray()))
    }

    suspend fun upload(path: String, type: String, body: ByteArray) {
        touch()
        send("PUT", path, type, body)
    }

    suspend fun end() = link.closeSession()

    private fun parse(body: ByteArray) = if (body.isEmpty()) JSONObject() else JSONObject(body.decodeToString())

    private companion object {
        const val IDLE_LIMIT = 15 * 60_000L
        val SIGNED_OUT = setOf("unauthenticated", "browser_session_required", "session_required")
    }
}

internal fun JSONObject.list(name: String): List<JSONObject> = optJSONArray(name).orEmpty()

private fun JSONArray?.orEmpty(): List<JSONObject> = this?.let { rows -> List(rows.length()) { rows.getJSONObject(it) } }.orEmpty()

/** A text of the server, or an empty one. JSON null would read as the word "null". */
internal fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name)

@Composable
internal fun serverDate(value: String): String = remember(value, AppUiText.locale()) {
    runCatching {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(AppUiText.locale())
            .format(OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault()))
    }.getOrDefault("")
}

/** Why something did not work, in words of the app. */
internal fun serverProblem(problem: Throwable): String = uiText(when (problem) {
    is ServerRefusal -> REFUSALS[problem.code] ?: when (problem.status) {
        401 -> R.string.connect_rejected
        403 -> R.string.srv_api_error_forbidden
        404 -> R.string.srv_api_error_not_found
        in 502..504 -> R.string.connect_unreachable
        in 500..599 -> R.string.srv_api_error_internal_error
        else -> R.string.srv_tools_action_error
    }
    is CoreException.ServerUnreachable -> R.string.connect_unreachable
    is CoreException.SignInRejected -> R.string.connect_rejected
    is CoreException.TotpRequired -> R.string.connect_code_needed
    is CoreException.TooManyAttempts -> R.string.connect_too_many
    is PrivateNetworkConsentRequired -> R.string.ui_browse_private_confirm_again
    else -> R.string.srv_tools_action_error
})

private val REFUSALS: Map<String, Int> = mapOf(
    "already_exists" to R.string.srv_api_error_already_exists,
    "avatar_dimensions" to R.string.srv_api_error_avatar_dimensions,
    "avatar_format" to R.string.srv_api_error_avatar_format,
    "avatar_too_large" to R.string.srv_api_error_avatar_too_large,
    "invalid_avatar" to R.string.srv_api_error_invalid_avatar,
    "cannot_delete_self" to R.string.srv_api_error_cannot_delete_self,
    "cannot_edit_self" to R.string.srv_api_error_cannot_edit_self,
    "device_limit" to R.string.srv_api_error_device_limit,
    "import_pending" to R.string.srv_api_error_import_pending,
    "invalid_code" to R.string.srv_api_error_invalid_code,
    "invalid_credentials" to R.string.connect_rejected,
    "invalid_state" to R.string.srv_api_error_invalid_state,
    "last_admin" to R.string.srv_api_error_last_admin,
    "pinned" to R.string.srv_api_error_pinned,
    "rate_limited" to R.string.srv_api_error_rate_limited,
    "request_already_reviewed" to R.string.srv_api_error_request_already_reviewed,
    "scan_in_progress" to R.string.srv_api_error_scan_in_progress,
    "subsonic_unavailable" to R.string.srv_api_error_subsonic_unavailable,
    "totp_required" to R.string.connect_code_needed,
    "wrong_password" to R.string.srv_api_error_wrong_password,
    "updates_apply_queued" to R.string.srv_api_error_updates_apply_queued,
    "updates_apply_unavailable" to R.string.srv_api_error_updates_apply_unavailable,
    "updates_backup_failed" to R.string.srv_api_error_updates_backup_failed,
    "updates_busy" to R.string.srv_api_error_updates_busy,
    "updates_disabled" to R.string.srv_api_error_updates_disabled,
    "updates_download_failed" to R.string.srv_api_error_updates_download_failed,
    "updates_install_failed" to R.string.srv_api_error_updates_install_failed,
    "updates_launcher_outdated" to R.string.srv_api_error_updates_launcher_outdated,
    "updates_notice_only" to R.string.srv_api_error_updates_notice_only,
    "updates_unusable" to R.string.srv_api_error_updates_unusable,
    "updates_verification_failed" to R.string.srv_api_error_updates_verification_failed,
)

/** Something read from the server for a page. */
internal class ServerData<T> {
    var value by mutableStateOf<T?>(null)
    var problem by mutableStateOf<Exception?>(null)
    var revision by mutableIntStateOf(0)
        private set

    fun reload() {
        revision++
    }
}

/** Reads while the page is on screen, again after [ServerData.reload], and every [every] milliseconds if asked. */
@Composable
internal fun <T> serverData(vararg keys: Any?, every: Long = 0, read: suspend () -> T): ServerData<T> {
    val data = remember(*keys) { ServerData<T>() }
    val current by rememberUpdatedState(read)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(data, data.revision, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                try {
                    data.value = current()
                    data.problem = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    data.problem = failure
                }
                delay(every)
            } while (every > 0)
        }
    }
    return data
}

/** The body of a page that needs [data]: waiting, what failed with a way to retry, or the content. */
@Composable
internal fun <T> WithServerData(data: ServerData<T>, content: @Composable (T) -> Unit) {
    data.problem?.let {
        Notice(serverProblem(it), error = true)
        EndRow { TextButton(onClick = data::reload) { Text(uiText(R.string.browse_retry)) } }
    }
    val value = data.value
    if (value != null) content(value) else if (data.problem == null) Notice(uiText(R.string.browse_detail_loading), busy = true)
}

/** One change at a time, with what came of it. */
internal class ServerWork(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var done by mutableStateOf<String?>(null)
    var problem by mutableStateOf<Exception?>(null)

    fun run(@StringRes said: Int? = null, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        done = null
        problem = null
        scope.launch {
            try {
                work()
                done = said?.let { uiText(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun rememberServerWork(): ServerWork {
    val scope = rememberCoroutineScope()
    return remember { ServerWork(scope) }
}

@Composable
internal fun WorkNotice(work: ServerWork) {
    work.problem?.let { Notice(serverProblem(it), error = true) }
    work.done?.let { Notice(it) }
}

/** Actions end at the edge of the page. */
@Composable
internal fun EndRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) { content() }
}

@Composable
internal fun ConfirmDialog(title: String, detail: String, action: String, danger: Boolean = true, close: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(detail) },
        confirmButton = {
            TextButton(onClick = { close(); confirm() }) {
                Text(action, color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(uiText(R.string.ui_cancel)) } })
}

/** Asks for the password before the account or the server can be changed. */
@Composable
internal fun ServerGate(app: AudiofonyxApplication, account: SavedAudioAccount, content: @Composable (ServerSession) -> Unit) {
    val open by app.serverSession.collectAsState()
    LaunchedEffect(open) {
        val session = open ?: return@LaunchedEffect
        while (true) {
            if (session.idle) app.closeServerSession(session)
            delay(30_000)
        }
    }
    val session = open?.takeIf { it.account == account && !it.idle }
    if (session != null) return content(session)
    val password = rememberTextFieldState()
    val work = rememberServerWork()
    var needsCode by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PageHeading(uiText(R.string.srv_app_unlock_title))
        Text(uiText(R.string.srv_app_unlock_help), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium)
        PasswordField(password, uiText(R.string.connect_password), !work.busy)
        if (needsCode) CodeField(code, !work.busy) { code = it }
        WorkNotice(work)
        EndRow {
            Button(enabled = !work.busy && password.text.isNotEmpty() && (!needsCode || code.length >= 6), onClick = {
                work.run {
                    try {
                        app.openServerSession(account, password.text.toString(), code)
                        password.clearText()
                    } catch (problem: CoreException.TotpRequired) {
                        needsCode = true
                        throw problem
                    }
                }
            }) { Text(uiText(R.string.srv_app_continue)) }
        }
    }
}

/** The password again, and the code when the account uses one, for what the server asks to confirm. */
internal class Reauthentication(val password: TextFieldState) {
    var code by mutableStateOf("")
    val ready get() = password.text.isNotEmpty()

    fun fields() = arrayOf<Pair<String, Any?>>("password" to password.text.toString(), "totp_code" to code)
}
