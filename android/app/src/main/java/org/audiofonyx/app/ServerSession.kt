package org.audiofonyx.app

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.audiofonyx.core.CoreException
import org.audiofonyx.core.FfiAccountSession

/** The server answered no, and why. */
internal class ServerRefusal(val status: Int, val code: String) : Exception(code)

/** What the pages of the account use to talk to the server, with the saved token. */
internal class ServerSession(val account: SavedAudioAccount, private val link: FfiAccountSession) {
    val admin = link.role() == "admin"
    val username: String = link.username()

    private suspend fun send(method: String, path: String, type: String, body: ByteArray): ByteArray {
        val reply = link.call(method, path, type, body)
        val status = reply.status.toInt()
        if (status in 200..299) return reply.body
        throw ServerRefusal(status, reply.code)
    }

    suspend fun bytes(path: String): ByteArray = send("GET", path, "", ByteArray(0))

    suspend fun delete(path: String) {
        send("DELETE", path, "application/json", "{}".toByteArray())
    }

    suspend fun upload(path: String, type: String, body: ByteArray) {
        send("PUT", path, type, body)
    }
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
    "avatar_dimensions" to R.string.srv_api_error_avatar_dimensions,
    "avatar_format" to R.string.srv_api_error_avatar_format,
    "avatar_too_large" to R.string.srv_api_error_avatar_too_large,
    "invalid_avatar" to R.string.srv_api_error_invalid_avatar,
    "rate_limited" to R.string.srv_api_error_rate_limited,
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
