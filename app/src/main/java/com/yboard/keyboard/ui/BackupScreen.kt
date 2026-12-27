package com.yboard.keyboard.ui

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.R
import com.yboard.keyboard.backup.BackupFile
import com.yboard.keyboard.backup.PhoneBackup
import com.yboard.keyboard.backup.UnusableBackup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Android's file picker filters by type, not by extension. With this type it leaves out photos, documents and apps. */
private const val BACKUP_TYPE = "application/octet-stream"

@Composable
internal fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var choosingPassword by rememberSaveable { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
    var file by remember { mutableStateOf<BackupFile?>(null) }
    var unusable by rememberSaveable { mutableStateOf<String?>(null) }
    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_TYPE)) { place ->
        if (place == null) PhoneBackup.discard(context) else scope.launch {
            saving = true
            toast(if (PhoneBackup.save(context, place)) "Backup saved" else "Couldn't save the backup")
            saving = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked = it }
    LaunchedEffect(picked) {
        try {
            file = picked?.let { PhoneBackup.read(context, it) }
        } catch (problem: UnusableBackup) {
            picked = null
            unusable = problem.message
        }
    }

    ScreenScaffold(Screen.BACKUP.title, onBack) {
        Section("Save a backup") {
            Explanation("One .yboard file with your settings, themes, words, OpenAI key and the stickers you made, encrypted with your password.")
            WideButton(R.drawable.ic_save, "Save backup", saving) { choosingPassword = true }
        }
        Section("Restore a backup") {
            Explanation("Replaces the settings, themes and words on this phone with the ones from the file. Stickers are added to the ones you have.")
            WideButton(R.drawable.ic_restore, "Choose a .yboard file", picked != null && file == null, ButtonDefaults.filledTonalButtonColors()) {
                pick.launch(arrayOf(BACKUP_TYPE))
            }
        }
        Section("Not in the backup") {
            Explanation("Clipboard history, sticker packs, AI usage, the typing log and the Gemma download.")
        }
    }

    if (choosingPassword) PasswordDialog(
        title = "Choose a password",
        text = "Use at least ${BackupFile.MIN_PASSWORD} characters and keep the password somewhere safe. Without it, nobody can open the backup.",
        button = "Continue", failure = "Couldn't make the backup.", new = true,
        onCancel = { choosingPassword = false },
    ) { password ->
        PhoneBackup.prepare(context, password)
        choosingPassword = false
        save.launch("Yboard-${LocalDate.now()}.yboard")
        null
    }

    file?.let { chosen ->
        val date = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .format(Instant.ofEpochMilli(chosen.created).atZone(ZoneId.systemDefault()))
        PasswordDialog(
            title = "Restore this backup?",
            text = "Saved on $date. It replaces the settings, themes and words on this phone, and the OpenAI key if it has one. Stickers are added.",
            button = "Restore", failure = "Couldn't restore the backup.", new = false,
            onCancel = { picked = null },
        ) { password ->
            val backup = withContext(Dispatchers.Default) { chosen.open(password) }
            if (backup == null) "Wrong password." else {
                PhoneBackup.restore(context, backup)
                picked = null
                toast("Backup restored")
                null
            }
        }
    }

    unusable?.let { reason ->
        AlertDialog(
            onDismissRequest = { unusable = null },
            title = { Text("Can't restore this file") },
            text = { Text(reason) },
            confirmButton = { TextButton(onClick = { unusable = null }) { Text("OK") } },
        )
    }
}

@Composable
private fun Explanation(text: String) =
    Text(text, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)

@Composable
private fun WideButton(
    icon: Int, label: String, working: Boolean, colors: ButtonColors = ButtonDefaults.buttonColors(), onClick: () -> Unit,
) {
    Button(onClick, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), enabled = !working, colors = colors) {
        if (working) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(painterResource(icon), null, Modifier.size(18.dp))
        Spacer(Modifier.size(8.dp))
        Text(label)
    }
}

/**
 * Asks for a password, twice if it is [new]. [onPassword] does the work and returns what is wrong with the password, or null.
 * The password is never part of the saved state, which Android can write to the disk.
 */
@Composable
private fun PasswordDialog(
    title: String, text: String, button: String, failure: String, new: Boolean,
    onCancel: () -> Unit, onPassword: suspend (String) -> String?,
) {
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var repeated by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    fun confirm() {
        if (working || password.isEmpty()) return
        problem = when {
            new && password.length < BackupFile.MIN_PASSWORD -> "Use at least ${BackupFile.MIN_PASSWORD} characters."
            new && password != repeated -> "The two passwords are different."
            else -> null
        }
        if (problem == null) scope.launch {
            working = true
            problem = try {
                onPassword(password)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure
            }
            working = false
        }
    }

    @Composable
    fun Field(label: String, value: String, last: Boolean, onChange: (String) -> Unit) = OutlinedTextField(
        value = value,
        onValueChange = { onChange(it); problem = null },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        singleLine = true,
        label = { Text(label) },
        isError = problem != null,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = KeyboardActions(onDone = { confirm() }),
        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show") } },
    )

    AlertDialog(
        onDismissRequest = { if (!working) onCancel() },
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(text)
                Field("Password", password, last = !new) { password = it }
                if (new) Field("Repeat the password", repeated, last = true) { repeated = it }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = ::confirm, enabled = password.isNotEmpty() && !working) {
                if (working) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                }
                Text(button)
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !working) { Text("Cancel") } },
    )
}
