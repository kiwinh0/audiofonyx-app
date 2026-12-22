package org.audiofonyx.app.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand

internal object DeviceQueueCommands {
    val Preview = SessionCommand("audiofonyx.preview_device_queue", Bundle.EMPTY)
    val Copy = SessionCommand("audiofonyx.copy_device_queue", Bundle.EMPTY)
    val Save = SessionCommand("audiofonyx.save_device_queue", Bundle.EMPTY)
}
