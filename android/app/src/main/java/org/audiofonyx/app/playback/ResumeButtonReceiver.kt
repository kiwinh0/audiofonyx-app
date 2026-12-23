package org.audiofonyx.app.playback

import android.content.Context
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaButtonReceiver
import org.audiofonyx.app.AudiofonyxApplication

/**
 * Android stops the app if a service started for a media button never shows its
 * player, which is what happens when there is nothing to play.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class ResumeButtonReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent): Boolean =
        SharedPlayerRegistry.hasQueue() || (context.applicationContext as AudiofonyxApplication).canStartPlayback()
}
