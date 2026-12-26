package com.yboard.keyboard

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
import com.yboard.keyboard.ui.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Keeps a download running after you close the app or the screen turns off. The notification [progressId] shows how
 * much has arrived, and [endId] what came of it.
 */
abstract class DownloadService(private val progressId: Int, private val endId: Int) : Service() {
    private val scope = MainScope()
    private var watch: Job? = null
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yboard:download")
    }

    protected abstract val title: String
    /** The page behind the progress, or null for the app as you left it. */
    protected open val page: String? = null
    /** Changes along with [percent]. */
    protected abstract val state: Flow<*>
    /** How much has arrived, or null when the download has ended. */
    protected abstract fun percent(): Int?
    /** What to tell you when it has ended, or null if the app shows it itself. */
    protected abstract fun end(): Notification?
    /** Goes on with the download that the service was started with. */
    protected abstract fun resume(intent: Intent)
    protected abstract fun stop()

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW))
        awake.acquire(TimeUnit.HOURS.toMillis(1))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The phone ended the app in the middle of the download. Android then starts the service again.
        if (intent != null && flags and START_FLAG_REDELIVERY != 0) resume(intent)
        manager.cancel(endId)
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, progressId, progress(percent() ?: 0), type)
        } catch (e: IllegalStateException) {
            refused(e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watch?.cancel()
        watch = scope.launch {
            state.map { percent() }.distinctUntilChanged()
                .onEach { if (it != null) manager.notify(progressId, progress(it)) }
                .first { it == null }
            end()?.let { manager.notify(endId, it) }
            stopSelf(startId)
        }
        return START_REDELIVER_INTENT
    }

    /** Android ends a download service after six hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = stop()

    override fun onDestroy() {
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    private fun progress(percent: Int) = notification(title, "$percent%", progressId, page)
        .setProgress(100, percent, false).setOngoing(true).apply {
            // Android would otherwise wait ten seconds before it shows this.
            if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }.build()

    protected fun notice(title: String, text: String, page: String): Notification = notification(title, text, endId, page)
        .setStyle(Notification.BigTextStyle().bigText(text)).setAutoCancel(true).build()

    private fun notification(title: String, text: String, id: Int, page: String?): Notification.Builder {
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (page != null) open.putExtra(MainActivity.EXTRA_OPEN, page)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_keyboard)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    companion object {
        private const val CHANNEL_ID = "downloads"

        /** [service] names the service, with what it needs to go on after the phone ended the app. */
        fun start(context: Context, service: Intent) {
            try {
                ContextCompat.startForegroundService(context, service)
            } catch (e: IllegalStateException) {
                refused(e)
            }
        }

        /** Android can say no, for example when the app isn't on screen. The download then runs as long as the app does. */
        private fun refused(e: Exception) {
            Log.w("YboardDownload", "The download goes on without a service: ${e.javaClass.simpleName}")
        }
    }
}
