package com.yboard.keyboard.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.YboardApp
import com.yboard.keyboard.ui.MainActivity
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Lets a recording become text after you closed the keyboard, also when the screen turns off. */
class DictationService : Service() {
    private val scope = MainScope()
    private var watch: Job? = null
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yboard:dictation")
    }

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        awake.acquire(TimeUnit.MINUTES.toMillis(10))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
        } catch (e: IllegalStateException) {
            refused(e)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        watch?.cancel()
        watch = scope.launch {
            (application as YboardApp).dictations.working.first { !it }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** Android ends a service like this one after six hours. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    /** From Android 12 on you only see this when it takes longer than ten seconds, or within two minutes of the last one. */
    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Voice typing", NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Writing down what you said")
            .setContentText("You'll find it in the text box or above the keys.")
            .setContentIntent(PendingIntent.getActivity(this, NOTIFICATION_ID, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "dictation"
        private const val NOTIFICATION_ID = 6

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, DictationService::class.java))
            } catch (e: IllegalStateException) {
                refused(e)
            }
        }

        /** Android can say no. The work then goes on as long as the app runs, and the recording is saved in any case. */
        private fun refused(e: Exception) {
            Log.w("YboardVoice", "Dictation goes on without a service: ${e.javaClass.simpleName}")
        }
    }
}

/** Sends a recording again that had no connection, as soon as there is one. */
class DictationRetryJob : JobService() {
    private val scope = MainScope()
    private val dictations get() = (application as YboardApp).dictations

    override fun onStartJob(params: JobParameters): Boolean {
        dictations.retry()
        scope.launch {
            dictations.working.first { !it }
            jobFinished(params, dictations.retryLater)
        }
        return true
    }

    /** The connection is gone again. */
    override fun onStopJob(params: JobParameters): Boolean = true

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal const val JOB_ID = 482

        fun schedule(context: Context) {
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, DictationRetryJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.SECONDS.toMillis(30), JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
            val scheduler = context.getSystemService(JobScheduler::class.java)
            // Android lets other jobs wait for each other, on mobile data for up to half an hour. It allows only so many
            // of these, though.
            if (Build.VERSION.SDK_INT >= 31) {
                if (scheduler.schedule(job.setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) return
                job.setExpedited(false)
            }
            if (scheduler.schedule(job.build()) != JobScheduler.RESULT_SUCCESS) {
                Log.w("YboardVoice", "Android did not schedule another try")
            }
        }
    }
}
