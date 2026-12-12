package com.yboard.keyboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.local.LocalQwen
import com.yboard.keyboard.local.PersonalGemma
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.local.TrainingSync

private val QwenModel.Variant.sizeMb get() = (size + 500_000) / 1_000_000

@Composable
fun LocalPredictionSection() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val catalog by QwenModel.state.collectAsState()
    val engine by LocalQwen.status.collectAsState()
    val personal by PersonalGemma.state.collectAsState()
    val downloadInProgress = catalog.models.values.any { it.downloading }
    var showGemmaTerms by rememberSaveable { mutableStateOf(false) }
    var modelToRemove by rememberSaveable { mutableStateOf<QwenModel.Variant?>(null) }
    Section("Local predictions", searchable = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("The selected model powers completions, next-word predictions, and swipe typing offline.", style = MaterialTheme.typography.bodyMedium)
        }
        Column(Modifier.selectableGroup()) {
            QwenModel.Variant.entries.forEachIndexed { index, variant ->
                if (index > 0) RowDivider()
                val model = catalog[variant]
                val selected = catalog.selected == variant
                val engineStatus = engine.takeIf { model.ready && selected && it.model == variant }
                val progress = (model.bytes.toFloat() / variant.size).coerceIn(0f, 1f)
                val percent = (progress * 100).toInt()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier.weight(1f)
                            .selectable(selected, enabled = model.ready, role = Role.RadioButton) {
                                if (QwenModel.requiresTerms(variant)) showGemmaTerms = true else QwenModel.select(variant)
                            }
                            .padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected, onClick = null, enabled = model.ready)
                        Column(Modifier.weight(1f)) {
                            Text(variant.label, style = MaterialTheme.typography.titleMedium)
                            Text(
                                when {
                                    model.removing -> "Removing…"
                                    model.downloading -> if (percent == 100) "Verifying download…" else "Downloading · $percent%"
                                    model.ready && engineStatus?.loading == true -> "Loading…"
                                    model.ready && selected && variant == QwenModel.Variant.GEMMA && personal.enabled -> "Personal Gemma in use"
                                    model.ready && selected -> "In use"
                                    model.ready -> "Downloaded"
                                    model.bytes > 0 && model.error == null -> "Paused · $percent%"
                                    else -> "${variant.sizeMb} MB download"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (model.ready) {
                        TextButton(
                            onClick = { modelToRemove = variant },
                            modifier = Modifier.padding(end = 12.dp).semantics {
                                contentDescription = "Remove ${variant.label}"
                            },
                        ) { Text("Remove") }
                    }
                }
                val error = model.error ?: engineStatus?.error
                if (!model.ready && !model.removing || error != null) {
                    Column(
                        Modifier.fillMaxWidth().padding(start = 52.dp, end = 20.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (model.downloading) {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        }
                        error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (model.downloading) {
                            OutlinedButton(onClick = { QwenModel.pause(variant) }) { Text("Pause download") }
                        } else if (!model.ready && !model.removing) {
                            Button(onClick = {
                                if (QwenModel.requiresTerms(variant)) showGemmaTerms = true else QwenModel.download(context, variant)
                            }, enabled = !downloadInProgress) {
                                Text(if (model.bytes > 0) "Resume download" else "Download model")
                            }
                        }
                    }
                }
            }
        }
    }
    PersonalGemmaSection(catalog)
    modelToRemove?.let { variant ->
        val fallback = QwenModel.fallbackFor(variant, catalog)
        val consequence = when {
            catalog.selected != variant -> ""
            fallback != null -> " Yboard will switch to ${fallback.label}."
            else -> " Download a model to resume completions, next-word predictions, and glide typing."
        }
        AlertDialog(
            onDismissRequest = { modelToRemove = null },
            title = { Text("Remove ${variant.label}?") },
            text = { Text("This frees about ${variant.sizeMb} MB. You can download it again.$consequence") },
            confirmButton = {
                TextButton(
                    onClick = {
                        QwenModel.remove(variant)
                        modelToRemove = null
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { modelToRemove = null }) { Text("Cancel") } },
        )
    }
    if (showGemmaTerms) {
        val variant = QwenModel.Variant.GEMMA
        val downloaded = catalog[variant].ready
        AlertDialog(
            onDismissRequest = { showGemmaTerms = false },
            title = { Text("Gemma Terms of Use") },
            text = {
                Column {
                    Text("Using Gemma requires agreeing to Google's Gemma Terms of Use, including its use restrictions.")
                    TextButton(onClick = { uriHandler.openUri(QwenModel.GEMMA_TERMS_URL) }) { Text("Read the terms") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    QwenModel.acceptGemmaTerms()
                    showGemmaTerms = false
                    if (downloaded) QwenModel.select(variant) else QwenModel.download(context, variant)
                }) { Text(if (downloaded) "Agree and use" else "Agree and download") }
            },
            dismissButton = { TextButton(onClick = { showGemmaTerms = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PersonalGemmaSection(catalog: QwenModel.Catalog) {
    val personal by PersonalGemma.state.collectAsState()
    val sync by TrainingSync.state.collectAsState()
    val browser = LocalUriHandler.current
    val base = QwenModel.Variant.GEMMA
    val baseReady = catalog[base].ready && !QwenModel.requiresTerms(base)
    val active = personal.enabled && catalog.selected == base
    val checkingModel = personal.busy && !sync.uploading
    val showDrafts = sync.capture || sync.pending > 0
    var editKey by remember { mutableStateOf(false) }
    Section("Personal Gemma", searchable = true) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                when {
                    personal.signingIn -> "Connecting to Cloudflare…"
                    checkingModel -> "Checking for your personal model…"
                    personal.installed != null -> "Downloaded · ${personal.installed?.createdAt.toString().take(10)}"
                    else -> "Download a model trained on your typing. Requires Gemma 3 270M Base."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (checkingModel) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            personal.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            personal.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (personal.signedIn) {
                Button(onClick = { PersonalGemma.download() }, enabled = !personal.busy) {
                    Text(if (personal.installed == null) "Download personal model" else "Check for model update")
                }
                TextButton(onClick = PersonalGemma::signOut, enabled = !personal.busy) { Text("Sign out") }
            } else {
                Button(onClick = {
                    PersonalGemma.signIn { uri -> runCatching { browser.openUri(uri.toString()) }.isSuccess }
                }, enabled = !personal.busy) { Text("Sign in with email") }
                TextButton(onClick = { editKey = true }, enabled = !personal.busy) {
                    Text("Use a download key")
                }
            }
        }
        if (personal.installed != null) {
            SwitchRow(
                "Use Personal Gemma",
                if (baseReady) "Use it for predictions and swipe typing" else "Download or enable Gemma 3 270M Base above",
                active,
                enabled = baseReady,
            ) { PersonalGemma.setEnabled(it) }
        }
        SwitchRow(
            "Sync training drafts", "Send encrypted WhatsApp and ChatGPT/Codex drafts daily",
            sync.capture, enabled = personal.signedIn || sync.capture,
        ) { TrainingSync.setCapture(it) }
        if (showDrafts) {
            val pending = if (sync.pending == 1) "1 draft queued" else "${sync.pending} drafts queued"
            val status = if (sync.uploading && sync.pending > 0) "Syncing encrypted drafts…" else sync.status
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(pending, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (sync.capture) {
                    OutlinedButton(
                        onClick = TrainingSync::syncNow,
                        enabled = personal.signedIn && sync.pending > 0 && !sync.uploading,
                    ) { Text("Sync drafts now") }
                }
                status?.let {
                    Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        SwitchRow(
            "Automatic model updates", "Check for a new adapter daily on Wi-Fi",
            sync.modelUpdates, enabled = personal.signedIn || sync.modelUpdates,
        ) { TrainingSync.setModelUpdates(it) }
        if (!showDrafts && sync.modelUpdates) {
            sync.status?.let {
                Text(it, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (editKey) {
        var key by remember { mutableStateOf("") }
        var rejected by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editKey = false },
            title = { Text("Personal Gemma download key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Copy the download key from the Yboard trainer on Unraid.")
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it; rejected = false },
                        label = { Text("Download key") },
                        supportingText = if (rejected) ({ Text("Enter the full download key.") }) else null,
                        isError = rejected,
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (PersonalGemma.setKey(key)) {
                        editKey = false
                        PersonalGemma.download()
                    } else rejected = true
                }) { Text("Save and check") }
            },
            dismissButton = {
                if (personal.hasKey) {
                    TextButton(onClick = {
                        editKey = false
                        PersonalGemma.download()
                    }) { Text("Use saved key") }
                } else {
                    TextButton(onClick = { editKey = false }) { Text("Cancel") }
                }
            },
        )
    }
}
