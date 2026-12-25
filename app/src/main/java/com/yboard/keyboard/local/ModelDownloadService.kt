package com.yboard.keyboard.local

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Keeps the Gemma download running after you leave the app or the screen turns off. */
class ModelDownloadService : Service() {
    private val scope = MainScope()
    private var watch: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yboard:download")
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))
        awake.acquire(TimeUnit.HOURS.toMillis(1))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        manager.cancel(STOPPED_ID)
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, PROGRESS_ID, progress(QwenModel.state.value.gemma.percent), type)
        } catch (e: IllegalStateException) {
            refused(e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watch?.cancel()
        watch = scope.launch {
            val last = QwenModel.state.map { it.gemma }
                .distinctUntilChanged { old, new -> old.percent == new.percent && old.downloading == new.downloading }
                .onEach { if (it.downloading) manager.notify(PROGRESS_ID, progress(it.percent)) }
                .first { !it.downloading }
            // The app shows the reason itself while it is open.
            if (!MainActivity.visible) last.error?.let { manager.notify(STOPPED_ID, stopped(it)) }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android ends a download service after six hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = QwenModel.pause()

    override fun onDestroy() {
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    private fun progress(percent: Int) = notification("Downloading Gemma", "$percent%", PROGRESS_ID, null)
        .setProgress(100, percent, false).setOngoing(true).build()

    private fun stopped(reason: String) =
        notification("Gemma isn't downloaded yet", reason, STOPPED_ID, MainActivity.OPEN_GEMMA)
            .setStyle(Notification.BigTextStyle().bigText(reason)).setAutoCancel(true).build()

    private fun notification(title: String, text: String, id: Int, screen: String?): Notification.Builder {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (screen != null) open.putExtra(MainActivity.EXTRA_OPEN, screen)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_keyboard)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val PROGRESS_ID = 2
        private const val STOPPED_ID = 3

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ModelDownloadService::class.java))
            } catch (e: IllegalStateException) {
                refused(e)
            }
        }

        /** Android can say no, for example when the app isn't on screen. The download then runs as long as the app does. */
        private fun refused(e: Exception) {
            Log.w("YboardModel", "The download goes on without a service: ${e.javaClass.simpleName}")
        }
    }
}
