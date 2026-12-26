package com.yboard.keyboard.update

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import com.yboard.keyboard.DownloadService
import com.yboard.keyboard.FileDownload
import com.yboard.keyboard.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.thread

/** The download of a new version. It goes on after you leave the page or close the app. */
object UpdateDownload {
    internal const val END_ID = 5
    internal const val RELEASE = "release"
    /** The update that has arrived, so you can still install it after the app was ended. */
    internal const val READY = "ready_release"

    data class State(
        val release: UpdateRelease? = null,
        val percent: Int = 0,
        val downloading: Boolean = false,
        /** The update is on the phone and can be installed. */
        val ready: Boolean = false,
        val error: String? = null,
    )

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private var transfer: FileDownload? = null
    private var page: ((UpdateRelease) -> Unit)? = null

    /** Whether the page with the updates is on screen, so that it needs no notification. */
    internal val onPage get() = page != null

    private fun preferences(context: Context) =
        context.getSharedPreferences(UpdateNotifications.PREFS_NAME, Context.MODE_PRIVATE)

    private fun dismiss(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(END_ID)

    /** Finds an update that arrived earlier and isn't installed yet. */
    fun initialize(context: Context) {
        val saved = preferences(context).getString(READY, null) ?: return
        val release = runCatching { UpdateRelease.restore(saved) }.getOrNull()
        val waits = release != null && release.isNewerThan(AppUpdater.installedVersionCode(context)) &&
            AppUpdater(context).cachedFile(release).isFile
        if (waits) mutable.value = State(release, ready = true) else forget(context)
    }

    @MainThread fun start(context: Context, release: UpdateRelease) {
        if (state.value.downloading) return
        val app = context.applicationContext
        val updater = AppUpdater(app)
        val download = updater.download(release)
        transfer = download
        mutable.value = State(release, downloading = true)
        app.getSystemService(NotificationManager::class.java).cancel(UpdateNotifications.NOTIFICATION_ID)
        DownloadService.start(app, Intent(app, UpdateDownloadService::class.java).putExtra(RELEASE, release.toJson()))
        thread(name = "update-download") {
            val next = try {
                updater.receive(release, download) { percent -> mutable.update { it.copy(percent = percent) } }
                preferences(app).edit().putString(READY, release.toJson()).commit()
                State(release, ready = true)
            } catch (e: Exception) {
                State(release, error = download.explain(e))
            }
            main.post {
                mutable.value = next
                if (next.ready) page?.invoke(release)
            }
        }
    }

    @MainThread fun cancel() { transfer?.stop() }

    /** The page is on screen. From there, an update that arrives goes straight on to [install]. */
    @MainThread fun showPage(context: Context, install: (UpdateRelease) -> Unit) {
        page = install
        dismiss(context)
    }

    /** The page with this [install] is gone. Another one can already be on screen. */
    @MainThread fun hidePage(install: (UpdateRelease) -> Unit) { if (page === install) page = null }

    fun clearError() = mutable.update { it.copy(error = null) }

    /** The update is installed, or its file is gone or useless. */
    fun forget(context: Context) {
        mutable.update { it.copy(ready = false) }
        preferences(context).edit().remove(READY).apply()
        dismiss(context)
    }
}

/** Keeps the download of an update running after you close the app or the screen turns off. */
class UpdateDownloadService : DownloadService(progressId = 4, endId = UpdateDownload.END_ID) {
    private val download get() = UpdateDownload.state.value
    private val name get() = "Yboard ${download.release?.versionName}"

    override val title get() = "Downloading $name"
    override val page = MainActivity.OPEN_DOWNLOAD
    override val state = UpdateDownload.state
    override fun percent() = download.run { percent.takeIf { downloading } }
    override fun end() = download.run {
        when {
            UpdateDownload.onPage -> null
            ready -> notice("$name is ready", "Tap to install it.", page)
            else -> error?.let { notice("$name isn't downloaded yet", it, page) }
        }
    }
    override fun resume(intent: Intent) {
        intent.getStringExtra(UpdateDownload.RELEASE)?.let { UpdateDownload.start(this, UpdateRelease.restore(it)) }
    }
    override fun stop() = UpdateDownload.cancel()
}
