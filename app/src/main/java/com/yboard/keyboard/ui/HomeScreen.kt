package com.yboard.keyboard.ui

import android.content.Intent
import android.provider.Settings
import android.view.ViewTreeObserver
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.R
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.settings.YboardSettings

@Composable
fun HomeScreen(
    settings: YboardSettings,
    onOpen: (Screen) -> Unit,
    onSearchPick: (SettingEntry) -> Unit = { onOpen(it.screen) },
    onGemma: () -> Unit = { onOpen(Screen.TYPING) },
) {
    val context = LocalContext.current
    val catalog by QwenModel.state.collectAsState()
    var setup by remember { mutableStateOf(Setup.keyboard(context)) }
    var others by remember { mutableStateOf(Setup.otherKeyboards(context)) }
    // Re-check setup whenever the user comes back (from system settings or the picker).
    val view = LocalView.current
    DisposableEffect(view) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (focused) {
                setup = Setup.keyboard(context)
                others = Setup.otherKeyboards(context)
            }
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose { view.viewTreeObserver.removeOnWindowFocusChangeListener(listener) }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            LogoBadge(52)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Yboard", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Your keyboard, your style",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        // Search: type "blur" or "trail" and jump straight to that setting.
        var query by rememberSaveable { mutableStateOf("") }
        SettingsSearchField(query) { query = it }
        Spacer(Modifier.height(16.dp))
        if (query.isNotBlank()) {
            SettingsSearchResults(query, onPick = onSearchPick)
        } else {

        val oldModel = catalog.retired
        if (!setup.done(SetupStep.SWITCH) || !catalog[catalog.selected].ready) {
            FinishSetupCard(setup, catalog.gemma) { onOpen(Screen.SETUP) }
            Spacer(Modifier.height(16.dp))
        } else if (oldModel != null) {
            SmallerGemmaCard(oldModel, catalog.gemma) {
                if (QwenModel.requiresTerms()) onGemma() else QwenModel.download(context)
            }
            Spacer(Modifier.height(16.dp))
        } else if (others.isNotEmpty() && !(android.os.Build.VERSION.SDK_INT >= 36 && settings.hideSystemBar)) {
            OnlyYboardCard(others) {
                context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            Spacer(Modifier.height(16.dp))
        } else {
            ReadyBanner()
            Spacer(Modifier.height(14.dp))
        }

        var tryText by remember { mutableStateOf("") }
        OutlinedTextField(
            value = tryText,
            onValueChange = { tryText = it },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            placeholder = { Text("Tap here to try Yboard…") },
        )

        Section("Look") {
            NavRow(R.drawable.ic_palette, "Themes", "${com.yboard.keyboard.settings.ThemePresets.visible.size} ready-made looks, plus your own") { onOpen(Screen.THEMES) }
            RowDivider()
            NavRow(R.drawable.ic_tune, "Customize look", "Transparency, colors, effects, photo, fonts") { onOpen(Screen.CUSTOMIZE) }
            RowDivider()
            NavRow(R.drawable.ic_height, "Layout & size", "Height, number row, toolbar, one-handed") { onOpen(Screen.LAYOUT) }
        }
        Section("Typing") {
            NavRow(R.drawable.ic_text_fields, "Typing", "Suggestions, swipe typing, Gemma, email") { onOpen(Screen.TYPING) }
            RowDivider()
            NavRow(R.drawable.ic_book, Screen.WORDS.title, "My words, text shortcuts, learned words") { onOpen(Screen.WORDS) }
            RowDivider()
            NavRow(R.drawable.ic_language, "Languages", "English and עברית") { onOpen(Screen.LANGUAGES) }
            RowDivider()
            NavRow(R.drawable.ic_vibration, "Sound & vibration", "Vibration and click sounds") { onOpen(Screen.SOUND) }
        }
        Section("AI") {
            NavRow(R.drawable.ic_mic, Screen.VOICE.title, "Talk instead of typing") { onOpen(Screen.VOICE) }
            RowDivider()
            NavRow(R.drawable.ic_sparkle, Screen.AI_MODELS.title, "Your API key, models and costs") { onOpen(Screen.AI_MODELS) }
        }
        Section("App") {
            NavRow(R.drawable.ic_check_circle, Screen.SETUP.title, "Permissions and the Gemma download") { onOpen(Screen.SETUP) }
            RowDivider()
            NavRow(R.drawable.ic_save, Screen.BACKUP.title, "Save everything to a file, or bring it back") { onOpen(Screen.BACKUP) }
            RowDivider()
            NavRow(R.drawable.ic_info, "About Yboard", "Version, privacy") { onOpen(Screen.ABOUT) }
        }
        }
        Spacer(Modifier.height(24.dp))
    }
    }
}

/** Shown until Yboard is the keyboard and has a model to swipe with. */
@Composable
internal fun FinishSetupCard(setup: SetupState, gemma: QwenModel.State, onOpen: () -> Unit) = GemmaCard(
    "Finish setting up",
    when {
        !setup.enabled -> "Yboard is still off. Turn it on to type with it."
        !setup.selected -> "Another keyboard is in use. Switch to Yboard to type with it."
        gemma.downloading -> "Gemma is downloading. Swiping and next-word suggestions work as soon as it's here."
        else -> "Gemma is missing. Swiping and next-word suggestions need it."
    },
    gemma, "Continue", onOpen,
)

/** Shown while the model of an earlier version is still in use. */
@Composable
internal fun SmallerGemmaCard(old: QwenModel.Variant, gemma: QwenModel.State, onDownload: () -> Unit) = GemmaCard(
    "Smaller, faster Gemma",
    gemma.error ?: "The model for suggestions and swiping now takes ${QwenModel.Variant.GEMMA.megabytes} instead of " +
        "${old.megabytes}. The old one keeps working until the new one is here.",
    gemma, if (gemma.bytes > 0) "Resume download" else "Download", onDownload,
)

/** Something to do, with a button for it. While Gemma is downloading, its progress takes the place of the button. */
@Composable
private fun GemmaCard(title: String, text: String, gemma: QwenModel.State, button: String, onClick: () -> Unit) {
    val content = MaterialTheme.colorScheme.onPrimaryContainer
    Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = content)
            Spacer(Modifier.height(4.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, color = content.copy(alpha = 0.8f))
            Spacer(Modifier.height(14.dp))
            if (gemma.downloading) LinearProgressIndicator(progress = { gemma.percent / 100f }, modifier = Modifier.fillMaxWidth())
            else Button(onClick = onClick) { Text(button) }
        }
    }
}

/** Shown when Yboard is active but other keyboards (like Gboard) are still turned on. */
@Composable
fun OnlyYboardCard(others: List<String>, onOpen: () -> Unit) {
    Surface(shape = RoundedCornerShape(26.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_check_circle), null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(
                    "Yboard is on",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Want only Yboard? While ${others.joinToString(", ")} " +
                    (if (others.size == 1) "is" else "are") +
                    " still turned on, Android shows its own switch-keyboard button under the keys. " +
                    "Turn ${if (others.size == 1) "it" else "them"} off and that button goes away.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
            )
            Spacer(Modifier.height(14.dp))
            Button(onClick = onOpen) { Text("Open keyboard list") }
        }
    }
}

@Composable
private fun ReadyBanner() {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(painterResource(R.drawable.ic_check_circle), null, tint = MaterialTheme.colorScheme.primary)
            Text("Yboard is your keyboard. Enjoy!", style = MaterialTheme.typography.bodyLarge)
        }
    }
}
