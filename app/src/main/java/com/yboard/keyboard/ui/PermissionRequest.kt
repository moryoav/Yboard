package com.yboard.keyboard.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/** Lets Android ask for a permission. Once Android stays [silent], only its settings help. */
internal class PermissionRequest(val silent: Boolean, val ask: () -> Unit)

@Composable
internal fun rememberPermissionRequest(permission: String, onAnswer: (Boolean) -> Unit = {}): PermissionRequest {
    val activity = LocalContext.current as? Activity
    var silent by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // After two refusals Android answers no at once, without showing anything.
        silent = !granted && activity?.shouldShowRequestPermissionRationale(permission) == false
        onAnswer(granted)
    }
    return PermissionRequest(silent) { launcher.launch(permission) }
}

/** Yboard's own page in Android's settings. */
internal fun appSettings(context: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
