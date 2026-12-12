package com.yboard.keyboard.local

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient

class TrainingSyncJob : JobService() {
    internal enum class Task(val id: Int) {
        UPLOAD_DRAFTS(482),
        UPDATE_MODEL(483);

        fun enabled(state: TrainingSync.State): Boolean = when (this) {
            UPLOAD_DRAFTS -> state.capture
            UPDATE_MODEL -> state.modelUpdates
        }
    }

    private data class Work(val client: OkHttpClient, val running: AtomicBoolean = AtomicBoolean(true))
    private val runningJobs = mutableMapOf<Int, Work>()

    override fun onStartJob(params: JobParameters): Boolean {
        val task = Task.entries.firstOrNull { it.id == params.jobId } ?: return false
        if (!task.enabled(TrainingSync.state.value)) return false
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = if (Build.VERSION.SDK_INT >= 28) params.network else connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(network)
        if (capabilities == null || !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            (task == Task.UPLOAD_DRAFTS && !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))) {
            if (Build.VERSION.SDK_INT >= 28) return false
            // Older schedulers can't wait for a specific transport. Back off and check again.
            Handler(Looper.getMainLooper()).post { jobFinished(params, task.enabled(TrainingSync.state.value)) }
            return true
        }
        val item = Work(PersonalGemma.scheduledClient(network))
        runningJobs[params.jobId] = item
        val started = PersonalGemma.syncDaily(task, item.client, item.running::get) { retry ->
            if (runningJobs[params.jobId] === item) {
                runningJobs.remove(params.jobId)
                jobFinished(params, retry)
            }
        }
        if (!started) runningJobs.remove(params.jobId)
        return started
    }

    override fun onStopJob(params: JobParameters): Boolean {
        runningJobs.remove(params.jobId)?.stop()
        return Task.entries.firstOrNull { it.id == params.jobId }?.enabled(TrainingSync.state.value) == true
    }

    override fun onDestroy() {
        runningJobs.values.forEach { it.stop() }
        runningJobs.clear()
        super.onDestroy()
    }

    private fun Work.stop() {
        running.set(false)
        client.dispatcher.cancelAll()
    }

    companion object {
        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val service = ComponentName(context, TrainingSyncJob::class.java)
            val state = TrainingSync.state.value
            Task.entries.forEach { task -> schedule(scheduler, service, task, task.enabled(state)) }
        }

        private fun schedule(scheduler: JobScheduler, service: ComponentName, task: Task, enabled: Boolean) {
            if (!enabled) {
                scheduler.cancel(task.id)
                return
            }
            val uploadingDrafts = task == Task.UPLOAD_DRAFTS
            val day = TimeUnit.DAYS.toMillis(1)
            val flex = if (uploadingDrafts) day else TimeUnit.HOURS.toMillis(8)
            if (scheduler.getPendingJob(task.id)?.flexMillis == flex) return
            val job = JobInfo.Builder(task.id, service)
                .setRequiresCharging(uploadingDrafts)
                .setPeriodic(day, flex)
                .setPersisted(true)
                .apply {
                    if (uploadingDrafts) setBackoffCriteria(TimeUnit.MINUTES.toMillis(2), JobInfo.BACKOFF_POLICY_LINEAR)
                    if (Build.VERSION.SDK_INT >= 28) {
                        setRequiredNetwork(NetworkRequest.Builder()
                            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .apply { if (uploadingDrafts) addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) }
                            .build())
                    } else {
                        setRequiredNetworkType(if (uploadingDrafts) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
                    }
                }
                .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                TrainingSync.status("Android could not schedule daily sync.")
            }
        }
    }
}

class TrainingSyncUpgradeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) TrainingSyncJob.schedule(context)
    }
}
