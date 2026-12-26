package com.yboard.keyboard.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.yboard.keyboard.update.AppUpdater
import com.yboard.keyboard.update.UpdateDownload
import com.yboard.keyboard.update.UpdateNotifications
import com.yboard.keyboard.update.UpdateRelease
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [request] is what a notification led here for: [MainActivity.OPEN_UPDATES] or [MainActivity.OPEN_DOWNLOAD]. */
@Composable
fun UpdatesSection(request: String?, onRequestHandled: () -> Unit) {
    val context = LocalContext.current
    val updater = remember { AppUpdater(context.applicationContext) }
    val installedCode = remember { AppUpdater.installedVersionCode(context) }
    val scope = rememberCoroutineScope()
    var releaseJson by rememberSaveable { mutableStateOf<String?>(null) }
    var checked by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingInstall by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val download by UpdateDownload.state.collectAsState()
    // What the last check found, or else the update that is on its way or already here.
    val release = releaseJson?.let { runCatching { UpdateRelease.restore(it) }.getOrNull() } ?: download.release

    fun install(info: UpdateRelease) {
        scope.launch {
            busy = "Verifying update…"
            error = null
            try {
                val file = updater.cachedFile(info)
                withContext(Dispatchers.IO) { updater.verifyApk(file, info) }
                context.startActivity(updater.installerIntent(file))
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = AppUpdater.friendly(e); UpdateDownload.forget(context) }
            finally { busy = null }
        }
    }

    val allowInstalls = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val pending = pendingInstall?.let { json -> runCatching { UpdateRelease.restore(json) }.getOrNull() }
        pendingInstall = null
        if (context.packageManager.canRequestPackageInstalls() && pending != null) install(pending)
        else error = "Allow Yboard to install updates, then tap Install update again."
    }

    fun beginInstall(info: UpdateRelease) {
        if (context.packageManager.canRequestPackageInstalls()) install(info)
        else {
            pendingInstall = info.toJson()
            try {
                allowInstalls.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            } catch (_: Exception) {
                pendingInstall = null
                error = "Open Android settings and allow Yboard to install unknown apps, then try again."
            }
        }
    }

    fun checkForUpdates() {
        if (busy != null || download.downloading) return
        busy = "Checking for updates…"
        error = null
        UpdateDownload.clearError()
        scope.launch {
            try {
                val latest = withContext(Dispatchers.IO) { updater.check() }
                releaseJson = latest?.toJson()
                checked = true
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = AppUpdater.friendly(e) }
            finally { busy = null }
        }
    }

    LaunchedEffect(request) {
        if (request == null) return@LaunchedEffect
        val info = download.release
        if (request == MainActivity.OPEN_UPDATES || info == null) checkForUpdates()
        else if (download.ready) beginInstall(info)
        // Otherwise the page shows how far the download is, or why it stopped.
        onRequestHandled()
    }

    LifecycleStartEffect(Unit) {
        val install = ::beginInstall
        UpdateDownload.showPage(context, install)
        onStopOrDispose { UpdateDownload.hidePage(install) }
    }

    Section("Updates", searchable = true) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val newer = release?.isNewerThan(installedCode) == true
            val ready = download.ready && download.release == release
            val status = when {
                download.downloading -> "Downloading update…"
                busy != null -> busy!!
                newer && ready -> "Version ${release!!.versionName} is ready to install."
                newer -> "Version ${release!!.versionName} is available."
                checked && release == null -> "No public release is available yet."
                checked && release!!.versionCode < installedCode -> "This version is newer than the latest public release."
                checked -> "You're up to date."
                else -> "Check the public GitHub releases for a newer version of Yboard."
            }
            Text(status, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyLarge)
            if (download.downloading) {
                LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth())
                Text("${download.percent}%. The download continues, even when you close Yboard.", style = MaterialTheme.typography.bodySmall)
            }
            (error ?: download.error)?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            if (download.downloading) {
                OutlinedButton(onClick = UpdateDownload::cancel) { Text("Cancel download") }
            } else {
                if (newer) {
                    Button(onClick = {
                        error = null
                        if (ready) beginInstall(release!!) else UpdateDownload.start(context, release!!)
                    }, enabled = busy == null) { Text(if (ready) "Install update" else "Download and install") }
                }
                OutlinedButton(onClick = ::checkForUpdates, enabled = busy == null) { Text("Check for updates") }
            }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateRelease.RELEASES_URL))) }
                    .onFailure { error = "No browser is available to open GitHub." }
            }) { Text("View releases on GitHub") }
            Text("Android asks you to approve installation. Your settings, words and saved API key are kept.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RowDivider()
        UpdateNotificationControls()
    }
}

@Composable
private fun UpdateNotificationControls() {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var enabled by remember { mutableStateOf(!preview && UpdateNotifications.canNotify(context)) }
    var useSettings by rememberSaveable { mutableStateOf(false) }
    val requestPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        enabled = UpdateNotifications.canNotify(context)
        useSettings = !granted
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (!preview && event == Lifecycle.Event.ON_RESUME) enabled = UpdateNotifications.canNotify(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(if (enabled) "Update notifications are on." else "Get a notification when a new version is available.",
            style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = {
            if (!useSettings && UpdateNotifications.needsPermission(context)) {
                requestPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                context.startActivity(UpdateNotifications.settingsIntent(context))
            }
        }) {
            Text(if (enabled || useSettings) "Update notification settings" else "Enable update notifications")
        }
    }
}
