package com.yboard.keyboard.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.yboard.keyboard.R
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.update.UpdateNotifications
import java.io.File

/** The steps of the setup, in the order they are shown. */
enum class SetupStep(val title: String, val summary: String, val icon: Int) {
    KEYBOARD("Turn on Yboard", "In Android's list of keyboards", R.drawable.ic_keyboard),
    SWITCH("Make it your keyboard", "Type with Yboard everywhere", R.drawable.ic_swap),
    GEMMA("Download Gemma", "For swipe typing and next words", R.drawable.ic_download),
    MICROPHONE("Allow the microphone", "Optional, for voice typing", R.drawable.ic_mic),
    NOTIFICATIONS("Allow notifications", "Optional, for news about updates", R.drawable.ic_notifications),
    UPDATES("Allow updates", "Optional, to install new versions", R.drawable.ic_system_update),
}

/** What is set up on this phone right now. */
data class SetupState(
    val enabled: Boolean = false,
    val selected: Boolean = false,
    val gemma: Boolean = false,
    val microphone: Boolean = false,
    val notifications: Boolean = false,
    val updates: Boolean = false,
) {
    fun done(step: SetupStep): Boolean = when (step) {
        SetupStep.KEYBOARD -> enabled
        SetupStep.SWITCH -> enabled && selected
        SetupStep.GEMMA -> gemma
        SetupStep.MICROPHONE -> microphone
        SetupStep.NOTIFICATIONS -> notifications
        SetupStep.UPDATES -> updates
    }

    /** The first open step after [step], or the first open step of all. */
    fun next(step: SetupStep? = null): SetupStep? =
        SetupStep.entries.firstOrNull { !done(it) && (step == null || it > step) }
}

object Setup {
    private const val OPEN = "open"
    private const val CLOSED = "closed"

    /**
     * On a new phone the app starts with the setup until you finish or leave it. Whoever already had Yboard turned on
     * never gets it unasked. This stays out of Android's backup, so a restored phone starts with the setup too.
     */
    fun opensByItself(context: Context): Boolean {
        val file = file(context)
        if (!file.exists()) file.writeText(if (keyboard(context).enabled) CLOSED else OPEN)
        return file.readText() == OPEN
    }

    fun close(context: Context) = file(context).writeText(CLOSED)

    private fun file(context: Context) = File(context.noBackupFilesDir, "setup")

    /** Whether Yboard is turned on and in use. */
    fun keyboard(context: Context) = SetupState(
        enabled = check { keyboards(context).any { it.packageName == context.packageName } },
        selected = check {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                .startsWith(context.packageName + "/")
        },
    )

    /** The state of every step. */
    fun read(context: Context) = keyboard(context).copy(
        gemma = QwenModel.state.value.gemma.ready,
        microphone = check {
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        },
        notifications = check { UpdateNotifications.canNotify(context) },
        updates = check { context.packageManager.canRequestPackageInstalls() },
    )

    /** Names of other keyboard apps that are turned on (e.g. Gboard). */
    fun otherKeyboards(context: Context): List<String> = try {
        keyboards(context).filter { it.packageName != context.packageName }
            .map { it.loadLabel(context.packageManager).toString() }
    } catch (e: Exception) {
        emptyList()
    }

    /** What to know about the connection before downloading, or null on Wi-Fi. */
    fun connectionNote(context: Context): String? {
        val network = context.getSystemService(ConnectivityManager::class.java)
        return when {
            network?.activeNetwork == null -> "You're offline right now."
            network.isActiveNetworkMetered -> "You're using mobile data right now."
            else -> null
        }
    }

    private fun keyboards(context: Context) =
        context.getSystemService(InputMethodManager::class.java).enabledInputMethodList

    private inline fun check(test: () -> Boolean): Boolean = try { test() } catch (e: Exception) { false }
}
