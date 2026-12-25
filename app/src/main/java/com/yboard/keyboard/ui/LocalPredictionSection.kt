package com.yboard.keyboard.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.local.LocalQwen
import com.yboard.keyboard.local.QwenModel

internal const val GEMMA = "Gemma"

/** Typing → Gemma: the model on the phone, its download and its removal. */
@Composable
fun LocalPredictionSection() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val catalog by QwenModel.state.collectAsState()
    val engine by LocalQwen.status.collectAsState()
    var showTerms by rememberSaveable { mutableStateOf(false) }
    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    val variant = QwenModel.Variant.GEMMA
    val model = catalog.gemma
    val engineStatus = engine.takeIf { model.ready && it.model == variant }
    val percent = model.percent
    Section(GEMMA, searchable = true) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text("This model powers completions, next-word predictions, and swipe typing offline.", style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)) {
                Text(variant.label, style = MaterialTheme.typography.titleMedium.copy(lineBreak = LineBreak.Heading))
                Text(
                    when {
                        model.removing -> "Removing…"
                        model.downloading -> if (percent == 100) "Verifying download…" else "Downloading · $percent%"
                        engineStatus?.loading == true -> "Loading…"
                        model.ready -> "In use"
                        model.bytes > 0 && model.error == null -> "Paused · $percent%"
                        else -> "${variant.megabytes} download"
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
                    Text("${it.label} (${it.megabytes}) stays in use until the new model is downloaded. Yboard then removes it.", style = MaterialTheme.typography.bodyMedium)
                }
                if (model.downloading) {
                    LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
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
    if (confirmRemoval) {
        AlertDialog(
            onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove Gemma?") },
            text = { Text("This frees about ${variant.megabytes}. Download it again to resume completions, next-word predictions, and glide typing.") },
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
