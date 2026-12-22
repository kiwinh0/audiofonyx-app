package org.audiofonyx.app

import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.audiofonyx.app.playback.DeviceQueueCommands
import org.audiofonyx.core.FfiAudiofonyxPlaybackDevice
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class QueueConfirmation(
    val title: String, val token: String, val count: Int, val index: Int, val position: Long,
)

@Composable
internal fun DeviceQueueResume(
    app: AudiofonyxApplication, account: SavedAudioAccount,
    paused: Boolean, send: suspend (SessionCommand, Bundle) -> SessionResult?,
    canImport: Boolean, canPublish: Boolean, share: QueueShareView,
) = key(account) {
    var devices by remember { mutableStateOf(emptyList<FfiAudiofonyxPlaybackDevice>()) }
    var guardedPublish by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(true) }
    var confirmation by remember { mutableStateOf<QueueConfirmation?>(null) }
    var message by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, revision, canImport, canPublish) {
        refreshing = true
        try {
            val listing = app.deviceQueuesFor(account)
            guardedPublish = listing.publishGuarded
            devices = if (canImport && listing.copySupported) listing.devices.filter {
                it.deviceId != "default" && it.currentId.isNotBlank() &&
                    it.revision > 0 && it.trackCount in 1u..100u
            } else emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            devices = emptyList()
            guardedPublish = false
        } finally {
            refreshing = false
        }
    }

    fun failed() {
        confirmation = null
        open = true
        message = R.string.device_resume_changed
        refreshing = true
        revision++
    }

    if (devices.isNotEmpty()) TextButton(onClick = {
        open = true
        message = null
        refreshing = true
        revision++
    }) { Text(stringResource(R.string.device_resume_open)) }

    if (canPublish && guardedPublish) SaveDeviceQueue(share, send)

    val reviewed = confirmation
    if (reviewed != null) {
        AlertDialog(
            onDismissRequest = { if (!busy) confirmation = null },
            title = { Text(stringResource(R.string.device_resume_confirm)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(reviewed.title)
                    Text(stringResource(R.string.device_resume_occurrence, reviewed.index + 1, reviewed.count))
                    Text(stringResource(R.string.device_resume_position,
                        playbackTime(reviewed.position), (reviewed.position % 1_000L).toInt()))
                    Text(stringResource(R.string.device_resume_replace))
                    if (!paused) Text(stringResource(R.string.device_resume_pause))
                }
            },
            confirmButton = {
                TextButton(enabled = paused && !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            val result = send(DeviceQueueCommands.Copy, Bundle().apply {
                                putString("confirmation", reviewed.token)
                            })
                            if (result?.resultCode == SessionResult.RESULT_SUCCESS) {
                                confirmation = null
                                open = false
                                message = R.string.device_resume_copied
                            } else failed()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed()
                        } finally {
                            busy = false
                        }
                    }
                }) { Text(stringResource(R.string.device_resume_copy)) }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { confirmation = null }) {
                Text(stringResource(R.string.community_cancel))
            } },
        )
    } else if (open) {
        AlertDialog(
            onDismissRequest = { if (!busy) open = false },
            title = { Text(stringResource(R.string.device_resume_open)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    if (!paused) Text(stringResource(R.string.device_resume_pause))
                    if (refreshing) Text(stringResource(R.string.browse_detail_loading))
                    else if (devices.isEmpty()) Text(stringResource(R.string.device_resume_empty))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp)) {
                        items(devices, key = { it.deviceId }) { device ->
                            TextButton(enabled = paused && !busy && !refreshing, onClick = {
                                busy = true
                                message = null
                                scope.launch {
                                    try {
                                        val result = send(DeviceQueueCommands.Preview, Bundle().apply {
                                            putString("source_id", device.deviceId)
                                            putLong("source_revision", device.revision)
                                        })
                                        val info = result?.extras
                                        val token = info?.getString("confirmation")
                                        val count = info?.getInt("track_count", 0) ?: 0
                                        val position = info?.getLong("position_ms", -1L) ?: -1L
                                        val index = info?.getInt("current_index", -1) ?: -1
                                        val title = info?.getString("current_title")
                                        if (result?.resultCode == SessionResult.RESULT_SUCCESS && !title.isNullOrBlank() &&
                                            !token.isNullOrBlank() && count in 1..100 && index in 0 until count && position >= 0L) {
                                            confirmation = QueueConfirmation(title, token, count, index, position)
                                        } else failed()
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (_: Exception) {
                                        failed()
                                    } finally {
                                        busy = false
                                    }
                                }
                            }, modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(device.currentTitle.ifBlank { stringResource(R.string.device_resume_saved) })
                                    val detail = listOf(device.currentArtist, queueDate(device.updatedAt),
                                        playbackTime(device.positionMs.coerceAtMost(Long.MAX_VALUE.toULong()).toLong()))
                                        .filter(String::isNotBlank).joinToString(" · ")
                                    Text(detail, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = { open = false }) {
                Text(stringResource(R.string.browse_close))
            } },
        )
    } else if (message == R.string.device_resume_copied) {
        Notice(stringResource(R.string.device_resume_copied))
    }
}

@Composable
private fun queueDate(value: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(value, locale) {
        runCatching { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale).withZone(ZoneId.systemDefault()).format(Instant.parse(value)) }.getOrDefault("")
    }
}
