package com.yboard.keyboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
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

@Composable
fun LocalPredictionSection() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val catalog by QwenModel.state.collectAsState()
    val engine by LocalQwen.status.collectAsState()
    val personal by PersonalGemma.state.collectAsState()
    var showTerms by rememberSaveable { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    val variant = QwenModel.Variant.GEMMA
    val sizeMb = (variant.size + 500_000) / 1_000_000
    val model = catalog.gemma
    val engineStatus = engine.takeIf { model.ready && it.model == variant }
    val progress = (model.bytes.toFloat() / variant.size).coerceIn(0f, 1f)
    val percent = (progress * 100).toInt()
    Section("Local predictions", searchable = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("This model powers completions, next-word predictions, and swipe typing offline.", style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)) {
                Text(variant.label, style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        model.removing -> "Removing…"
                        model.downloading -> if (percent == 100) "Verifying download…" else "Downloading · $percent%"
                        engineStatus?.loading == true -> "Loading…"
                        model.ready && personal.enabled -> "Personal Gemma in use"
                        model.ready -> "In use"
                        model.bytes > 0 && model.error == null -> "Paused · $percent%"
                        else -> "$sizeMb MB download"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (model.ready) {
                TextButton(
                    onClick = { confirmRemoval = true },
                    modifier = Modifier.padding(end = 12.dp).semantics {
                        contentDescription = "Remove ${variant.label}"
                    },
                ) { Text("Remove") }
            }
        }
        val error = model.error ?: engineStatus?.error
        if (!model.ready && !model.removing || error != null) {
            Column(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                catalog.retired?.let {
                    Text("${it.label} stays in use until Gemma is downloaded. Yboard then removes it.", style = MaterialTheme.typography.bodyMedium)
                }
                if (model.downloading) {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                if (model.downloading) {
                    OutlinedButton(onClick = QwenModel::pause) { Text("Pause download") }
                } else if (!model.ready && !model.removing) {
                    Button(onClick = {
                        if (QwenModel.requiresTerms()) showTerms = true else QwenModel.download(context)
                    }) {
                        Text(if (model.bytes > 0) "Resume download" else "Download model")
                    }
                }
            }
        }
    }
    PersonalGemmaSection(catalog)
    if (confirmRemoval) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove ${variant.label}?") },
            text = { Text("This frees about $sizeMb MB. Download it again to resume completions, next-word predictions, and glide typing.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        QwenModel.remove()
                        confirmRemoval = false
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } },
        )
    }
    if (showTerms) {
        AlertDialog(
            onDismissRequest = { showTerms = false },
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
                    showTerms = false
                    QwenModel.download(context)
                }) { Text("Agree and download") }
            },
            dismissButton = { TextButton(onClick = { showTerms = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PersonalGemmaSection(catalog: QwenModel.Catalog) {
    val personal by PersonalGemma.state.collectAsState()
    val sync by TrainingSync.state.collectAsState()
    val browser = LocalUriHandler.current
    val baseReady = catalog.gemma.ready
    val active = personal.enabled && catalog.selected == QwenModel.Variant.GEMMA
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
                if (baseReady) "Use it for predictions and swipe typing" else "Download Gemma 3 270M Base above",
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
