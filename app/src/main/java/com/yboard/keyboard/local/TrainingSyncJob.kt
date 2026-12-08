package com.yboard.keyboard.local

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient

class TrainingSyncJob : JobService() {
    private data class Work(val client: OkHttpClient, val running: AtomicBoolean = AtomicBoolean(true))
    private var work: Work? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = if (Build.VERSION.SDK_INT >= 28) params.network else connectivity.activeNetwork
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
        val item = Work(PersonalGemma.scheduledClient(network))
        work = item
        val started = PersonalGemma.syncDaily(item.client, item.running::get) { retry ->
            if (work === item) {
                work = null
                jobFinished(params, retry)
            }
        }
        if (!started) work = null
        return started
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stop()
        return TrainingSync.state.value.active
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun stop() {
        work?.let {
            it.running.set(false)
            it.client.dispatcher.cancelAll()
        }
        work = null
    }

    companion object {
        internal const val JOB_ID = 482

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!TrainingSync.state.value.active) {
                scheduler.cancel(JOB_ID)
                return
            }
            if (scheduler.getPendingJob(JOB_ID) != null) return
            val job = JobInfo.Builder(JOB_ID, ComponentName(context, TrainingSyncJob::class.java))
                .setRequiresCharging(true)
                .setPeriodic(TimeUnit.DAYS.toMillis(1), TimeUnit.HOURS.toMillis(8))
                .setPersisted(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= 28) {
                        setRequiredNetwork(NetworkRequest.Builder()
                            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                            .build())
                    } else {
                        setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                    }
                }
                .build()
            if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                TrainingSync.status("Android could not schedule daily sync.")
            }
        }
    }
}
