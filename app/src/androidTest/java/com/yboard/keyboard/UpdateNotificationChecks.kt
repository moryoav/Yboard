package com.yboard.keyboard

import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.provider.Settings
import com.yboard.keyboard.update.AppUpdater
import com.yboard.keyboard.update.UpdateCheckJob
import com.yboard.keyboard.update.UpdateDownload
import com.yboard.keyboard.update.UpdateNotifications
import com.yboard.keyboard.update.UpdateRelease
import java.util.concurrent.TimeUnit

/** Exercises Android's real notification service with a synthetic release. */
internal class UpdateNotificationChecks(private val instrumentation: Instrumentation) {
    private val context = object : ContextWrapper(instrumentation.targetContext) {
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("${name}_test", mode)
    }
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val preferences = context.getSharedPreferences(UpdateNotifications.PREFS_NAME, Context.MODE_PRIVATE)
    private val version = AppUpdater.installedVersionCode(context)
    private val release = UpdateRelease("v99.0.0", "99.0.0", version + 1, "Yboard-v99.0.0.apk",
        1, "a".repeat(64), "https://github.com/moryoav/Yboard/releases/download/v99.0.0/Yboard-v99.0.0.apk")

    private fun posted(id: Int = UpdateNotifications.NOTIFICATION_ID) =
        manager.activeNotifications.firstOrNull { it.id == id }?.notification

    private fun await(label: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (!condition()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out: $label" }
            SystemClock.sleep(100)
        }
    }

    private fun show(info: UpdateRelease) = UpdateNotifications.showIfNewer(context, info)

    fun run(scenario: String): String {
        instrumentation.waitForIdleSync()
        val jobs = context.getSystemService(JobScheduler::class.java)
        val scheduled = checkNotNull(jobs.getPendingJob(UpdateCheckJob.JOB_ID))
        check(scheduled.isPeriodic && scheduled.isPersisted)
        check(scheduled.intervalMillis == TimeUnit.DAYS.toMillis(3))
        @Suppress("DEPRECATION")
        check(scheduled.networkType == JobInfo.NETWORK_TYPE_ANY)

        when (scenario) {
            "denied" -> {
                check(!UpdateNotifications.canNotify(context))
                // The switch for the whole app is off. With a channel, Android's page would only switch that channel.
                val settings = UpdateNotifications.settingsIntent(context)
                check(settings.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS && !settings.hasExtra(Settings.EXTRA_CHANNEL_ID))
                show(release)
                check(posted() == null && preferences.getLong(UpdateNotifications.LAST_VERSION, 0) == 0L)
            }
            "post" -> {
                check(UpdateNotifications.canNotify(context))
                val settings = UpdateNotifications.settingsIntent(context)
                check(settings.getStringExtra(Settings.EXTRA_CHANNEL_ID) == UpdateNotifications.CHANNEL_ID)
                show(release.copy(versionCode = version))
                check(posted() == null)
                show(release)
                val deadline = SystemClock.elapsedRealtime() + 2500
                while (posted() == null && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
                val alert = checkNotNull(posted()) { "Android did not post the update alert" }
                check(alert.extras.getString(Notification.EXTRA_TITLE) == "Yboard 99.0.0 is available")
                check(alert.contentIntent != null && alert.channelId == UpdateNotifications.CHANNEL_ID)
                check(preferences.getLong(UpdateNotifications.LAST_VERSION, 0) == release.versionCode)
            }
            "dedupe" -> {
                check(UpdateNotifications.canNotify(context))
                check(preferences.getLong(UpdateNotifications.LAST_VERSION, 0) == release.versionCode)
                check(posted() == null) { "Tap the test notification before rerunning" }
                show(release)
                SystemClock.sleep(250)
                check(posted() == null) { "Yboard alerted twice for the same version" }
                check(preferences.edit().remove(UpdateNotifications.LAST_VERSION).commit())
            }
            "download" -> {
                // It arrived, then the app was ended before you installed it.
                val file = AppUpdater(context).cachedFile(release).apply { parentFile?.mkdirs(); writeText("synthetic") }
                check(preferences.edit().putString(UpdateDownload.READY, release.toJson()).commit())
                UpdateDownload.initialize(context)
                check(UpdateDownload.state.value == UpdateDownload.State(release, ready = true))
                file.delete()
                UpdateDownload.initialize(context)
                check(!UpdateDownload.state.value.ready && !preferences.contains(UpdateDownload.READY))

                // A new page can open before the old one has gone.
                val old = { _: UpdateRelease -> }
                val new = { _: UpdateRelease -> }
                instrumentation.runOnMainSync {
                    UpdateDownload.showPage(context, old)
                    UpdateDownload.showPage(context, new)
                    UpdateDownload.hidePage(old)
                    check(UpdateDownload.onPage)
                    UpdateDownload.hidePage(new)
                    check(!UpdateDownload.onPage)
                }

                // GitHub has no such version. With the page closed, a notification says so.
                instrumentation.runOnMainSync { UpdateDownload.start(context, release) }
                check(UpdateDownload.state.value.downloading)
                await("answer from GitHub") { !UpdateDownload.state.value.downloading }
                check(UpdateDownload.state.value.error == "The download server returned HTTP 404. Try again later.") { "${UpdateDownload.state.value}" }
                await("notification") { posted(UpdateDownload.END_ID) != null }
                val alert = checkNotNull(posted(UpdateDownload.END_ID))
                check(alert.extras.getString(Notification.EXTRA_TITLE) == "Yboard 99.0.0 isn't downloaded yet")
                check(alert.contentIntent != null)
                manager.cancel(UpdateDownload.END_ID)
            }
            else -> error("Unknown notification test scenario")
        }
        return "Persisted update job and notification scenario passed (${scenario})"
    }
}
