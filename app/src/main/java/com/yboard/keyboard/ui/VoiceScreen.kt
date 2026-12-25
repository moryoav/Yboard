package com.yboard.keyboard.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.OpenAi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VoiceScreen(settings: YboardSettings, onModels: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf(if (preview) null else ApiKeyStore.get(context)) }
    var input by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    fun allowed() = !preview && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    var micAllowed by remember { mutableStateOf(allowed()) }
    val microphone = rememberPermissionRequest(Manifest.permission.RECORD_AUDIO) { micAllowed = it }
    LifecycleResumeEffect(Unit) {
        micAllowed = allowed()
        onPauseOrDispose { }
    }

    fun check(key: String) {
        checking = true
        result = null
        scope.launch {
            val problem = withContext(Dispatchers.IO) { OpenAi.checkKey(key) }
            checking = false
            result = if (problem == null) true to "The key works. You're ready to talk." else false to problem
        }
    }

    ScreenScaffold("Voice typing", onBack) {
        Section("OpenAI API key", searchable = true) {
            val current = saved
            if (current != null) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(painterResource(R.drawable.ic_check_circle), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(10.dp))
                    Text("Key saved: ${ApiKeyStore.masked(current)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = {
                        ApiKeyStore.clear(context)
                        saved = null
                        result = null
                    }) { Text("Remove") }
                }
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; result = null },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(14.dp),
                singleLine = true,
                label = { Text(if (current == null) "Paste your key (starts with sk-)" else "Paste a new key to replace it") },
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrect = false),
                trailingIcon = {
                    TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
                },
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {
                        val key = ApiKeyStore.clean(input)
                        if (key.length < 20) {
                            result = false to "That doesn't look like a whole key. Copy it again from OpenAI."
                        } else {
                            ApiKeyStore.set(context, key)
                            saved = key
                            input = ""
                            showKey = false
                            check(key)
                        }
                    },
                    enabled = input.isNotBlank() && !checking,
                    modifier = Modifier.weight(1f),
                ) { Text("Save key") }
                OutlinedButton(
                    onClick = { saved?.let { check(it) } },
                    enabled = saved != null && !checking,
                    modifier = Modifier.weight(1f),
                ) { Text(if (checking) "Checking…" else "Test key") }
            }
            result?.let { (ok, text) ->
                Text(
                    text,
                    color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                )
            }
            HintText(
                "Make a key at platform.openai.com → API keys. Yboard keeps it encrypted on this phone, " +
                    "leaves it out of clipboard history, and only ever sends it to OpenAI. A backup you save includes it, encrypted with your password."
            )
        }

        Section("Microphone", searchable = true) {
            if (micAllowed) {
                Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_check_circle), null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.size(10.dp))
                    Text("Yboard can use the microphone", style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Button(
                        onClick = { if (microphone.silent) context.startActivity(appSettings(context)) else microphone.ask() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(painterResource(R.drawable.ic_mic), null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.size(8.dp))
                        Text(if (microphone.silent) "Open settings" else "Allow microphone")
                    }
                }
                HintText(if (microphone.silent) MICROPHONE_SILENT else "Yboard records between the Start and Stop taps.")
            }
        }

        Section("Dictation") {
            val opts = listOf("auto", "en", "he")
            SegmentRow("Languages you speak", listOf("Both", "English", "עברית"), opts.indexOf(settings.voiceLanguages).coerceAtLeast(0)) { i ->
                Prefs.update { it.copy(voiceLanguages = opts[i]) }
            }
            NavRow(R.drawable.ic_tune, "Dictation review", "Model and reasoning settings", onModels)
        }

        Section("How to use it", searchable = true) {
            Text(
                "Tap the mic on the keyboard to record. Tap Stop to transcribe the recording and revise the draft. " +
                    "Typing a key, moving the cursor, or closing the keyboard cancels voice typing.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp),
            )
            Fold("Things you can say", Modifier.padding(start = 18.dp, end = 20.dp, bottom = 8.dp)) {
                Text(
                    "•  \"It costs five thousand dollars. Change dollars to euros.\" → It costs 5000 euros.\n" +
                    "•  \"Remove the last sentence\"\n" +
                    "•  \"Remove the question mark\"\n" +
                    "•  \"New line\" / \"שורה חדשה\"",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 2.dp, top = 8.dp),
                )
            }
        }

        Section("Privacy") {
            FoldingText(
                "When you tap Stop, Yboard sends the recording to OpenAI for transcription. " +
                    "The review model receives the transcript and the full draft in the active field. " +
                    "AI predictions send the text before the cursor only when they're turned on. " +
                    "Sticker creation sends your message when you tap Sticker or Recreate. " +
                    "OpenAI charges your account for what you use.",
                MaterialTheme.typography.bodyMedium,
                MaterialTheme.colorScheme.onSurface,
                Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}
