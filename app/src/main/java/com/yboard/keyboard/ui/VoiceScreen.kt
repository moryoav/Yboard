package com.yboard.keyboard.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.voice.ApiKeyStore

@Composable
fun VoiceScreen(settings: YboardSettings, onKey: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val preview = LocalInspectionMode.current
    val hasKey = remember { !preview && ApiKeyStore.get(context) != null }
    fun allowed() = !preview && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED
    var micAllowed by remember { mutableStateOf(allowed()) }
    val microphone = rememberPermissionRequest(Manifest.permission.RECORD_AUDIO) { micAllowed = it }
    LifecycleResumeEffect(Unit) {
        micAllowed = allowed()
        onPauseOrDispose { }
    }

    ScreenScaffold("Voice typing", onBack) {
        if (!hasKey) Section {
            NavRow(R.drawable.ic_sparkle, "Add your OpenAI key", "Voice typing needs it to turn your recording into text", onKey)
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
                HintText(if (microphone.silent) MICROPHONE_SILENT else "Yboard listens after you tap the microphone, until you tap Stop or close the keyboard.")
            }
        }

        Section("Dictation") {
            val opts = listOf("auto", "en", "he")
            SegmentRow("Languages you speak", listOf("Both", "English", "עברית"), opts.indexOf(settings.voiceLanguages).coerceAtLeast(0)) { i ->
                Prefs.update { it.copy(voiceLanguages = opts[i]) }
            }
            ModelRow(AiFeature.REVIEW, settings)
        }

        Section("How to use it", searchable = true) {
            Text(
                "Tap the mic on the keyboard, speak, and tap Stop. Typing or closing the keyboard counts as Stop too. " +
                    "Tap × to throw the recording away.\n\n" +
                    "While you stay in the same text box, the text goes in by itself. If you leave it, the text waits above the keys " +
                    "until you tap it. Without internet, Yboard keeps the recording and tries again once you're online.",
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
            Text(
                "$VOICE_SENDS OpenAI charges your account for what you use.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}
