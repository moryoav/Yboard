package com.yboard.keyboard

import android.app.Instrumentation
import android.app.job.JobScheduler
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import com.yboard.keyboard.ime.TrainingDraftCapture
import com.yboard.keyboard.local.TrainingDraftStore
import com.yboard.keyboard.local.TrainingSync
import com.yboard.keyboard.local.TrainingSyncJob.Task
import java.io.File
import java.util.UUID

internal object TrainingDraftChecks {
    fun run(test: Instrumentation): String {
        test.runOnMainSync {
            var enabled = true
            val drafts = mutableListOf<Pair<String, String>>()
            val capture = TrainingDraftCapture({ enabled }) { app, text -> drafts += app to text }
            val editable = SpannableStringBuilder()
            val connection = object : BaseInputConnection(View(test.targetContext), true) {
                override fun getEditable() = editable
                override fun getExtractedText(request: ExtractedTextRequest?, flags: Int) = ExtractedText().apply {
                    text = editable.toString()
                    startOffset = 0
                    partialStartOffset = -1
                }
            }
            fun reset(value: String = "") {
                editable.replace(0, editable.length, value)
                Selection.setSelection(editable, editable.length)
            }
            fun editor(app: String, flags: Int = 0) = EditorInfo().apply {
                packageName = app
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                imeOptions = flags
            }
            val whatsapp = editor("com.whatsapp")
            reset()
            capture.start(whatsapp, connection, false)
            val typed = capture.wrap(connection, "typing")
            check(typed.commitText("This draft has a typo", 1))
            Selection.setSelection(editable, 0, editable.length)
            check(typed.commitText("This draft has been corrected", 1))
            reset()
            capture.selection(connection, 0, 0)
            capture.finish()
            check(drafts == listOf("com.whatsapp" to "This draft has been corrected"))

            capture.start(editor("com.android.chrome"), connection, false)
            capture.wrap(connection, "typing").commitText("Do not collect this browser text", 1)
            capture.finish()
            reset()
            capture.start(editor("com.openai.chatgpt", EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING), connection, false)
            capture.wrap(connection, "typing").commitText("Do not collect this private field", 1)
            capture.finish()
            reset()
            capture.start(editor("com.whatsapp", EditorInfo.IME_ACTION_SEARCH), connection, false)
            capture.wrap(connection, "typing").commitText("Do not collect this search query", 1)
            capture.finish()
            reset("Text already in the editor")
            capture.start(whatsapp, connection, false)
            capture.wrap(connection, "typing").commitText(" and something I added", 1)
            capture.finish()
            reset()
            capture.start(whatsapp, connection, false)
            capture.wrap(connection, "clipboard_suggestion").commitText("Do not collect this pasted text", 1)
            capture.finish()
            reset()
            capture.start(editor("com.openai.chatgpt"), connection, false)
            capture.wrap(connection, "typing").commitText("Do not collect after pausing sync", 1)
            enabled = false
            capture.finish()
            check(drafts.size == 1)

            val previous = TrainingSync.state.value
            val scheduler = test.targetContext.getSystemService(JobScheduler::class.java)
            try {
                TrainingSync.setCapture(false)
                TrainingSync.setModelUpdates(true)
                val update = checkNotNull(scheduler.getPendingJob(Task.UPDATE_MODEL.id))
                check(!update.isRequireCharging && update.isPersisted && update.isPeriodic)
                check(scheduler.getPendingJob(Task.UPLOAD_DRAFTS.id) == null)

                TrainingSync.setCapture(true)
                check(checkNotNull(scheduler.getPendingJob(Task.UPLOAD_DRAFTS.id)).isRequireCharging)
                check(scheduler.getPendingJob(Task.UPDATE_MODEL.id) == update)

                TrainingSync.setModelUpdates(false)
                check(scheduler.getPendingJob(Task.UPDATE_MODEL.id) == null)
                check(scheduler.getPendingJob(Task.UPLOAD_DRAFTS.id) != null)
            } finally {
                TrainingSync.setCapture(previous.capture)
                TrainingSync.setModelUpdates(previous.modelUpdates)
            }
        }

        val name = "training-test-${UUID.randomUUID()}.sqlite3"
        val file = File(test.targetContext.noBackupFilesDir, name)
        val app = "com.openai.chatgpt"
        val draft = "Synthetic draft for the encrypted queue"
        try {
            val first = TrainingDraftStore(test.targetContext, name).use { store ->
                store.append(app, draft)
                store.append(app, draft)
                check(store.count() == 1)
                checkNotNull(store.nextBatch())
            }
            check(first.envelope.copyOfRange(0, 4).decodeToString() == "YBT1")
            check(draft !in first.envelope.decodeToString())
            TrainingDraftStore(test.targetContext, name).use { store ->
                store.append(app, "Synthetic draft added during upload")
                val retry = checkNotNull(store.nextBatch())
                check(retry.id == first.id && retry.envelope.contentEquals(first.envelope))
                store.acknowledge(retry)
                check(store.count() == 1 && store.nextBatch()?.id != first.id)
            }
        } finally {
            android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
        }
        return "Verified draft privacy, encrypted acknowledgements, and independent charging requirements"
    }
}
