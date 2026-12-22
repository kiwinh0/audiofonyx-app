package org.audiofonyx.app

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.app.playback.DeviceQueueCommands

internal data class QueueShareView(
    val revision: Int, val selectedId: String?, val selectedIndex: Int?, val title: String, val size: Int,
)

private data class SavedQueueSummary(val count: Int, val index: Int, val position: Long)

@Composable
internal fun SaveDeviceQueue(
    current: QueueShareView, send: suspend (SessionCommand, Bundle) -> SessionResult?,
) {
    var reviewed by remember { mutableStateOf<QueueShareView?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf<SavedQueueSummary?>(null) }
    val scope = rememberCoroutineScope()
    val eligible = current.selectedId != null && (current.selectedIndex ?: -1) in 0 until current.size && current.size in 1..100
    if (eligible) TextButton(enabled = !busy, onClick = {
        failure = false
        success = null
        reviewed = current
    }) { Text(stringResource(R.string.device_save_open)) }

    reviewed?.let { checkpoint ->
        val unchanged = eligible && checkpoint == current
        AlertDialog(
            onDismissRequest = { if (!busy) reviewed = null },
            title = { Text(stringResource(R.string.device_save_confirm)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(checkpoint.title)
                    Text(stringResource(R.string.device_save_explain))
                    if (!unchanged) Text(stringResource(R.string.device_save_changed))
                }
            },
            confirmButton = {
                TextButton(enabled = unchanged && !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val result = send(DeviceQueueCommands.Save, Bundle())
                            val position = result?.extras?.getLong("position_ms", -1L) ?: -1L
                            val count = result?.extras?.getInt("track_count", 0) ?: 0
                            val index = result?.extras?.getInt("current_index", -1) ?: -1
                            if (result?.resultCode == SessionResult.RESULT_SUCCESS && position >= 0L &&
                                count in 1..100 && index in 0 until count) {
                                success = SavedQueueSummary(count, index, position)
                            } else failure = true
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failure = true
                        } finally {
                            reviewed = null
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.device_save_action)) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { reviewed = null }) {
                Text(stringResource(R.string.community_cancel))
            } },
        )
    }
    if (failure) Notice(stringResource(R.string.device_save_failed), error = true)
    success?.let { (count, index, position) ->
        Notice(stringResource(R.string.device_save_done, index + 1, count, playbackTime(position)))
    }
}
