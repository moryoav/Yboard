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
        DAILY_DRAFTS(482),
        UPDATE_MODEL(483),
        UPLOAD_DRAFTS(484);

        fun enabled(state: TrainingSync.State): Boolean = when (this) {
            DAILY_DRAFTS, UPLOAD_DRAFTS -> state.capture
            UPDATE_MODEL -> state.modelUpdates
        }
    }

    private data class Work(val client: OkHttpClient, val running: AtomicBoolean = AtomicBoolean(true))
    private val runningJobs = mutableMapOf<Int, Work>()

    override fun onStartJob(params: JobParameters): Boolean {
        val task = Task.entries.firstOrNull { it.id == params.jobId } ?: return false
        if (!task.enabled(TrainingSync.state.value)) return false
        if (task == Task.DAILY_DRAFTS) {
            if (requestUpload(this)) return false
            TrainingSync.status("Android could not start draft sync.")
            return retry(params, task)
        }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = if (Build.VERSION.SDK_INT >= 28) params.network else connectivity.activeNetwork
        if (network == null || (task == Task.UPDATE_MODEL &&
                connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true)) {
            return retry(params, task)
        }
        val item = Work(PersonalGemma.scheduledClient(network))
        runningJobs[params.jobId] = item
        val started = PersonalGemma.runScheduledSync(task, item.client, item.running::get) { retry ->
            if (runningJobs[params.jobId] === item) {
                runningJobs.remove(params.jobId)
                jobFinished(params, retry)
            }
        }
        if (!started) runningJobs.remove(params.jobId)
        return started
    }

    private fun retry(params: JobParameters, task: Task): Boolean {
        Handler(Looper.getMainLooper()).post { jobFinished(params, task.enabled(TrainingSync.state.value)) }
        return true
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
            scheduleDaily(scheduler, service, Task.DAILY_DRAFTS, state.capture)
            scheduleDaily(scheduler, service, Task.UPDATE_MODEL, state.modelUpdates)
            if (!state.capture) scheduler.cancel(Task.UPLOAD_DRAFTS.id)
        }

        // Daily sync and the settings button share a single upload job, including receipt retries.
        fun requestUpload(context: Context, immediate: Boolean = false): Boolean {
            val state = TrainingSync.state.value
            if (!state.capture) return false
            val scheduler = context.getSystemService(JobScheduler::class.java)
            val id = Task.UPLOAD_DRAFTS.id
            if (state.uploading || (!immediate && scheduler.getPendingJob(id) != null)) return true
            val job = JobInfo.Builder(id, ComponentName(context, TrainingSyncJob::class.java))
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(TimeUnit.MINUTES.toMillis(2), JobInfo.BACKOFF_POLICY_LINEAR)
            if (immediate && Build.VERSION.SDK_INT >= 31) {
                if (scheduler.schedule(job.setExpedited(true).build()) == JobScheduler.RESULT_SUCCESS) return true
                job.setExpedited(false)
            }
            return scheduler.schedule(job.build()) == JobScheduler.RESULT_SUCCESS
        }

        private fun scheduleDaily(scheduler: JobScheduler, service: ComponentName, task: Task, enabled: Boolean) {
            if (!enabled) {
                scheduler.cancel(task.id)
                return
            }
            val day = TimeUnit.DAYS.toMillis(1)
            val job = JobInfo.Builder(task.id, service)
                .setPeriodic(day, if (task == Task.DAILY_DRAFTS) day else TimeUnit.HOURS.toMillis(8))
                .setPersisted(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .apply {
                    if (task == Task.UPDATE_MODEL && Build.VERSION.SDK_INT >= 28) {
                        setRequiredNetwork(NetworkRequest.Builder()
                            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build())
                    }
                }
                .build()
            if (scheduler.getPendingJob(task.id) == job) return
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
