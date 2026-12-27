package com.yboard.keyboard.ui

import android.view.WindowManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.*
import com.yboard.keyboard.usage.UsagePricing
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.AiStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat

/** What voice typing and the other AI features send. One text for all pages, so that none of them is out of date. */
internal const val VOICE_SENDS = "When a recording ends, voice typing sends it to OpenAI with My words and the text of the field. If you tap × instead, nothing is sent."
internal const val AI_SENDS = "$VOICE_SENDS New sticker sends the text it is made from, and emoji sprinkle sends your message. " +
    "With a key saved, Yboard also sends My words to OpenAI to find their spelling in the other language."

/** The model IDs of your OpenAI account, once they were loaded. */
private var accountModels by mutableStateOf(emptyList<String>())

@Composable
fun AiModelsScreen(settings: YboardSettings, onUsage: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val statuses by AiStatus.results.collectAsState()
    ScreenScaffold(Screen.AI_MODELS.title, onBack) {
        ApiKeySection()
        Section("Models") {
            listOf(AiFeature.FILE, AiFeature.REVIEW, AiFeature.SPRINKLE, AiFeature.SPELLING, AiFeature.STICKER).forEach { feature ->
                ModelRow(feature, settings)
                statuses[feature]?.let { HintText(it) }
            }
            HintText("A new sticker is made only when you ask for one. Tap New sticker or Another version on the sticker screen. OpenAI bills each one separately from text. Stickers you have, and packs, cost nothing.")
            HintText("Speech models must support their transcription endpoint.")
            OutlinedButton(onClick = {
                val key = ApiKeyStore.get(context)
                if (key == null) error = "Add your API key first."
                else {
                    loading = true
                    error = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { OpenAi.models(key) } }
                        result.onSuccess { accountModels = it }.onFailure { error = OpenAi.friendly(it) }
                        loading = false
                    }
                }
            }, enabled = !loading, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                Text(if (loading) "Loading models…" else "Load models from my account")
            }
            if (accountModels.isNotEmpty()) HintText("${accountModels.size} models loaded. Open a feature to search them.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
        }
        Section {
            NavRow(R.drawable.ic_chart, Screen.AI_USAGE.title, "Tokens and estimated cost by day, week and month", onUsage)
        }
        Section("Privacy") {
            Text(
                "$AI_SENDS OpenAI charges your account for what you use.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
            )
        }
    }
}

/** A feature and its model. A tap opens the choice right there. */
@Composable
internal fun ModelRow(feature: AiFeature, settings: YboardSettings) {
    val choice = settings.aiModels[feature]
    var editing by remember { mutableStateOf(false) }
    val icon = when (feature) {
        AiFeature.FILE -> R.drawable.ic_mic
        AiFeature.STICKER -> R.drawable.ic_sticker
        else -> R.drawable.ic_tune
    }
    val details = when (feature) {
        AiFeature.FILE -> choice.model
        AiFeature.STICKER -> "${choice.model} · Planning: " +
            if (choice.model.startsWith("gpt-image-2.6") && choice.effort != "none") choice.effort else "model default"
        else -> "${choice.model} · Reasoning: ${reasoningLabel(choice)}" + if (choice.serviceTier != null) " · Fast mode" else ""
    }
    NavRow(icon, feature.title, details) { editing = true }
    if (editing) {
        var model by remember(feature) { mutableStateOf(choice.model) }
        var effort by remember(feature) { mutableStateOf(choice.effort) }
        var effortMenu by remember { mutableStateOf(false) }
        var fast by remember(feature) { mutableStateOf(choice.fast) }
        val fastFactor = if (feature.text) UsagePricing.fastFactor(model) else null
        val noReasoning = !feature.text || model.startsWith("gpt-4")
        val image = feature == AiFeature.STICKER
        val imagePlanning = image && model.startsWith("gpt-image-2.6")
        val efforts = if (imagePlanning) listOf("low", "medium", "high", "default") else AiModels.effortsFor(model)
        val selectedEffort = if (noReasoning && !imagePlanning) "none"
            else effort.takeIf { it in efforts } ?: feature.defaultEffort.takeIf { it in efforts } ?: "low"
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text(feature.title) },
            text = {
                // Fits the dialog into the space above the keyboard, which would cover Save otherwise.
                val window = (LocalView.current.parent as? DialogWindowProvider)?.window
                @Suppress("DEPRECATION")
                LaunchedEffect(window) { window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE) }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(model, { model = it.trim() }, label = { Text("Model ID or search") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrect = false))
                    val suggested = when {
                        image -> listOf("gpt-image-2.6-flare", "gpt-image-2.6-sunburst", "gpt-image-2.5-flare", "gpt-image-2.5-sunburst")
                        feature == AiFeature.REVIEW -> listOf("gpt-6-luna", "gpt-6.2-sol")
                        else -> emptyList()
                    }
                    val search = if (suggested.isNotEmpty() && (model == choice.model || model in suggested)) "" else model
                    val matches = (listOf(feature.defaultModel, choice.model) + suggested + accountModels.filter { !image || it.startsWith("gpt-image") })
                        .distinct().filter { it.contains(search, true) }
                    if (matches.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 160.dp)) {
                        items(matches.take(40)) { id ->
                            Text(id, Modifier.fillMaxWidth().clickable { model = id }.padding(vertical = 12.dp),
                                style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(if (image) "Image planning" else "Reasoning", style = MaterialTheme.typography.labelLarge)
                    if (noReasoning && !imagePlanning) Text(if (image) "Uses the image model's default planning" else if (feature.text) "None (this model has no reasoning step)" else "Not supported for transcription")
                    else Box {
                        OutlinedButton(onClick = { effortMenu = true }) { Text(selectedEffort.replaceFirstChar { it.uppercase() }) }
                        DropdownMenu(effortMenu, { effortMenu = false }) {
                            efforts.forEach { value ->
                                DropdownMenuItem(text = { Text(if (value == "default") "Model default" else value.replaceFirstChar { it.uppercase() }) },
                                    onClick = { effort = value; effortMenu = false })
                            }
                        }
                    }
                    if (fastFactor != null) Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp)
                            .toggleable(fast, role = Role.Checkbox, onValueChange = { fast = it }).padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = fast, onCheckedChange = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text("Fast mode", style = MaterialTheme.typography.bodyLarge)
                            val price = if (fastFactor == 2.0) "twice" else DecimalFormat("0.##").format(fastFactor) + " times"
                            Text("Quicker answers from the same model, at $price the price.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text(if (image) "Use a GPT Image model. An unsupported model or planning level reports an API error; Yboard keeps your selection."
                        else "An unsupported model or reasoning level will report an API error. Yboard keeps your selection.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    Prefs.update { it.copy(aiModels = it.aiModels.with(feature, AiModel(model, selectedEffort, fast && fastFactor != null))) }
                    editing = false
                }, enabled = model.isNotBlank() && model.none { it.isWhitespace() }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Cancel") } },
        )
    }
}

private fun reasoningLabel(choice: AiModel): String = when {
    choice.model.startsWith("gpt-4") -> "none"
    choice.effort == "default" -> "model default"
    else -> choice.effort
}
