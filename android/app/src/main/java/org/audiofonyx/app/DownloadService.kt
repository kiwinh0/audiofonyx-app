package org.audiofonyx.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.audiofonyx.app.playback.DownloadStatus

/** Keeps the process alive while there are downloads, so that leaving the app does not stop them. */
class DownloadService : Service() {
    private val scope = MainScope()
    private var watch: Job? = null

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, uiText(R.string.ui_downloads), NotificationManager.IMPORTANCE_LOW),
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_car_download)
            .setContentTitle(uiText(R.string.ui_downloads))
            .setOngoing(true)
            .setProgress(0, 0, true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        ServiceCompat.startForeground(this, NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        val app = application as AudiofonyxApplication
        watch?.cancel()
        watch = scope.launch {
            // Waiting for Wi-Fi can take days; that does not deserve a permanent notification.
            app.downloads.status.first { statuses ->
                statuses.values.none { it == DownloadStatus.Queued || it is DownloadStatus.Running }
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    // Android 15 limits how long this kind of service may run.
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION = 2001

        // Android refuses to start it from the background; the download itself still runs then.
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java)) }
        }
    }
}
