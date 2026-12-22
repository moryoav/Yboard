package com.yboard.keyboard

import android.content.Context
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.settings.AiModels
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.voice.MicStream
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.PendingVoiceRecording
import com.yboard.keyboard.voice.VoiceDispatcher
import com.yboard.keyboard.voice.VoiceDraft
import com.yboard.keyboard.voice.VoiceRecorder
import com.yboard.keyboard.voice.VoiceServices
import com.yboard.keyboard.voice.VoiceTyping
import com.yboard.keyboard.voice.Wav
import okhttp3.Call
import java.io.File
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

internal object VoiceRegression {
    private class MainQueue : VoiceDispatcher {
        private val tasks = ArrayDeque<() -> Unit>()
        override fun post(task: () -> Unit) { tasks.addLast(task) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst()() }
    }

    private class WorkerQueue : AbstractExecutorService() {
        private val tasks = ArrayDeque<Runnable>()
        private var closed = false
        override fun execute(task: Runnable) {
            check(!closed)
            tasks.addLast(task)
        }
        override fun shutdown() { closed = true }
        override fun shutdownNow() = tasks.toMutableList().also { tasks.clear(); shutdown() }
        override fun isShutdown() = closed
        override fun isTerminated() = closed && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }

    private class Session(
        val input: InputConnection,
        val recording: PendingVoiceRecording,
        var revised: String = "It costs 5000 euros.",
        private val model: AiModel = AiModels()[AiFeature.REVIEW],
    ) {
        val main = MainQueue()
        val worker = WorkerQueue()
        val stages = mutableListOf<String?>()
        val levels = mutableListOf<Float>()
        val errors = mutableListOf<String>()
        val applied = mutableListOf<String>()
        var transcriptions = 0
        var reviews = 0
        var stopped = false
        var transcript = "It costs five thousand dollars. Change dollars to euros."
        var reviewedDraft: VoiceDraft? = null
        var reviewedModel: AiModel? = null
        var transcribeError: Exception? = null
        var reviewError: Exception? = null
        lateinit var microphone: MicStream.Listener
        val openedMicrophone get() = ::microphone.isInitialized
        val wav = Wav.encode(ByteArray(4_800) { (it % 10).toByte() }, OpenAi.SAMPLE_RATE)

        private val services = object : VoiceServices() {
            override val dispatcher = main
            override val worker get() = this@Session.worker

            override fun microphone(listener: MicStream.Listener): VoiceRecorder {
                microphone = listener
                return object : VoiceRecorder {
                    override fun start() { stopped = false }
                    override fun stop() { stopped = true }
                }
            }

            override fun transcribe(
                key: String, wav: ByteArray, languages: List<String>, context: String,
                vocabulary: List<String>, pairs: List<Pair<String, String>>, onCall: (Call) -> Unit,
            ): String {
                check(stopped || !openedMicrophone)
                check(!recording.isSaving && recording.read().contentEquals(wav))
                check(wav.contentEquals(this@Session.wav))
                check(languages == listOf("en", "he"))
                transcriptions++
                transcribeError?.let { throw it }
                return transcript
            }

            override fun review(
                key: String, draft: VoiceDraft, transcript: String, model: AiModel, onCall: (Call) -> Unit,
            ): String {
                check(transcriptions == 1 && transcript == this@Session.transcript)
                reviewedDraft = draft
                reviewedModel = model
                reviews++
                reviewError?.let { throw it }
                return revised
            }
        }

        val voice = VoiceTyping("synthetic-test-key", listOf("en", "he"), model, object : VoiceTyping.Host {
            override fun inputConnection() = input
            override fun onVoiceUi(status: String?, level: Float, recording: Boolean) {
                if (stages.isEmpty() || stages.last() != status) stages += status
                if (recording) levels += level
            }
            override fun showMessage(text: String) { errors += text }
            override fun onDictated(text: String) { applied += text }
            override fun onPendingRecordingChanged() = Unit
        }, recording, services = services)

        fun deliverRecording() {
            microphone.onRecordingComplete(wav)
            main.drain()
        }

        fun finish() {
            voice.stop()
            deliverRecording()
            worker.drain()
            main.drain()
        }
    }

    private fun editor(context: Context, initial: String, start: Int, end: Int = start): EditText =
        EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(initial)
            setSelection(start, end)
        }

    private fun editorConnection(editor: EditText): InputConnection =
        checkNotNull(editor.onCreateInputConnection(EditorInfo()))

    fun checkComposer(context: Context, connection: InputConnection) {
        val recording = PendingVoiceRecording(File(context.cacheDir, "composer-voice-test.wav"))
        recording.remove()
        try {
            val session = Session(connection, recording)
            session.voice.start()
            check(session.voice.isActive)
            session.finish()
            check(connection.getTextBeforeCursor(100, 0).toString() == session.revised)
            check(session.errors.isEmpty())
        } finally {
            recording.remove()
        }
    }

    fun run(context: Context): Int {
        val file = File(context.cacheDir, "voice-regression-test.wav")
        val recording = PendingVoiceRecording(file)
        recording.remove()
        var passed = 0
        fun scenario(name: String, block: () -> Unit) {
            try {
                block()
                passed++
            } catch (e: Throwable) {
                throw AssertionError("$name: ${e.message}", e)
            } finally {
                recording.remove()
            }
        }
        scenario("Recording waits for Stop and submits once") {
            val editor = editor(context, "", 0)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            listOf(0f, 0.4f, 0f, 0.73f).forEach(session.microphone::onLevel)
            session.main.drain()
            check(session.levels == listOf(0f, 0f, 0.4f, 0f, 0.73f))
            check(session.stages == listOf("Recording"))
            check(session.transcriptions == 0 && editor.text.isEmpty())
            session.voice.stop()
            session.voice.stop()
            session.deliverRecording()
            session.deliverRecording()
            check(session.stages == listOf("Recording", "Saving…", "Transcribing…"))
            check(editor.text.isEmpty())
            session.worker.drain()
            check(editor.text.isEmpty())
            session.main.drain()
            check(session.stages == listOf("Recording", "Saving…", "Transcribing…", "Reviewing…", null))
            check(session.applied == listOf(session.revised))
            check(!recording.isPending)
            check(session.transcriptions == 1 && session.reviews == 1)
            check(editor.text.toString() == session.revised && editor.selectionStart == session.revised.length)
        }
        scenario("Recording toolbar cancels by touch or accessibility and discards late audio") {
            for (useAccessibility in listOf(false, true)) {
                val initial = "Keep this."
                val editor = editor(context, initial, 4)
                val session = Session(editorConnection(editor), recording)
                val settings = YboardSettings()
                val toolbar = ToolbarView(context).apply {
                    applySettings(settings.copy(toolbarShortcuts =
                        settings.toolbarShortcuts.withVisibility(ToolbarShortcut.MENU, false)))
                    val width = (resources.displayMetrics.density * 320).toInt()
                    measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                    layout(0, 0, measuredWidth, measuredHeight)
                }
                toolbar.listener = object : ToolbarView.Listener {
                    override fun onToolbar(action: ToolbarShortcut) = error("Unexpected shortcut: $action")
                    override fun onCancelRecording() = session.voice.end()
                }
                val cancel = R.id.action_cancel_recording
                check(!toolbar.performAccessibilityAction(cancel, null))
                session.voice.start()
                toolbar.setVoice("Recording", 0f, true)
                check(toolbar.createAccessibilityNodeInfo().actionList.any { it.id == cancel && it.label == "Cancel recording" })
                if (useAccessibility) {
                    check(toolbar.performAccessibilityAction(cancel, null))
                } else {
                    val time = SystemClock.uptimeMillis()
                    val x = 24 * context.resources.displayMetrics.density
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(time, time, action, x, toolbar.height / 2f, 0)
                        try { check(toolbar.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                }
                check(session.stopped && !session.voice.isActive)
                session.deliverRecording()
                session.microphone.onRecordingError("Late recorder error")
                session.main.drain()
                session.worker.drain()
                check(session.transcriptions == 0 && session.reviews == 0)
                check(!recording.isPending)
                check(session.stages == listOf("Recording", null) && session.errors.isEmpty())
                check(editor.text.toString() == initial && editor.selectionStart == 4)
            }
        }
        scenario("Review sees both sides of a selection and the custom model") {
            val editor = editor(context, "Bring milk for tomorrow.", 10, 6)
            val choice = AiModel("gpt-6.2-sol", "low")
            val session = Session(editorConnection(editor), recording, "Bring bread for tomorrow.", choice)
            session.voice.start()
            session.finish()
            check(session.reviewedModel == choice)
            check(session.reviewedDraft == VoiceDraft("Bring milk for tomorrow.", 6, 10))
            check(editor.text.toString() == session.revised && editor.selectionStart == 11)
        }
        scenario("English command can remove punctuation from Hebrew") {
            val initial = "יש הרבה פתרונות מוכנים היום?"
            val editor = editor(context, initial, initial.length)
            val session = Session(editorConnection(editor), recording, initial.dropLast(1))
            session.transcript = "Remove the question mark."
            session.voice.start()
            session.finish()
            check(editor.text.toString() == initial.dropLast(1))
            check(editor.selectionStart == editor.text.length)
        }
        scenario("Command can clear the entire draft") {
            val editor = editor(context, "First. Second.", 14)
            val session = Session(editorConnection(editor), recording, "")
            session.transcript = "Clear everything."
            session.voice.start()
            session.finish()
            check(editor.text.isEmpty() && session.applied == listOf(""))
        }
        scenario("An unchanged review commits nothing") {
            val editor = editor(context, "Keep this.", 10)
            val session = Session(editorConnection(editor), recording, "Keep this.")
            session.voice.start()
            session.finish()
            check(session.errors.isEmpty() && session.applied.isEmpty() && !recording.isPending)
        }
        scenario("No speech skips review") {
            val editor = editor(context, "Keep this.", 10)
            val session = Session(editorConnection(editor), recording).apply { transcript = " " }
            session.voice.start()
            session.finish()
            check(session.reviews == 0 && session.errors == listOf("No speech was heard."))
            check(!recording.isPending)
            check(editor.text.toString() == "Keep this.")
        }
        scenario("Recorder failure skips both API calls") {
            val editor = editor(context, "", 0)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.microphone.onRecordingError("No audio was recorded.")
            session.main.drain()
            check(session.transcriptions == 0 && !session.voice.isActive)
            check(session.errors == listOf("No audio was recorded."))
        }
        scenario("Cursor move cancels recording") {
            val editor = editor(context, "Original.", 9)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.voice.onSelectionChanged(2, 2)
            session.deliverRecording()
            session.worker.drain()
            check(session.transcriptions == 0 && !session.voice.isActive)
        }
        scenario("Finishing input ignores the late review and keeps the audio") {
            val editor = editor(context, "Original.", 9)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.voice.stop()
            session.deliverRecording()
            session.worker.drain()
            session.voice.end()
            session.main.drain()
            check(editor.text.toString() == "Original." && session.applied.isEmpty())
            check(recording.read().contentEquals(session.wav))
        }
        scenario("A same-length external draft change is preserved") {
            val editor = editor(context, "One.", 4)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.voice.stop()
            session.deliverRecording()
            editor.text.replace(0, 4, "Two.")
            editor.setSelection(4)
            session.worker.drain()
            session.main.drain()
            check(editor.text.toString() == "Two." && session.applied.isEmpty())
            check(recording.isPending)
            check(session.errors == listOf("The draft changed before dictation was ready."))
        }
        scenario("Provider failure leaves the draft untouched") {
            val editor = editor(context, "Keep this.", 10)
            val session = Session(editorConnection(editor), recording)
            session.reviewError = OpenAi.ApiError(500, "Review failed")
            session.voice.start()
            session.finish()
            check(session.transcriptions == 1 && session.reviews == 1)
            check(session.errors == listOf("OpenAI: Review failed") && editor.text.toString() == "Keep this.")
            check(recording.read().contentEquals(session.wav))
        }
        scenario("Failed transcription skips review") {
            val editor = editor(context, "Keep this.", 10)
            val session = Session(editorConnection(editor), recording)
            session.transcribeError = OpenAi.ApiError(500, "Transcription failed")
            session.voice.start()
            session.finish()
            check(session.transcriptions == 1 && session.reviews == 0)
            check(session.errors == listOf("OpenAI: Transcription failed") && editor.text.toString() == "Keep this.")
            val retry = Session(editorConnection(editor), PendingVoiceRecording(file))
            retry.voice.start()
            check(!retry.openedMicrophone && retry.stages == listOf("Transcribing…"))
            retry.worker.drain()
            retry.main.drain()
            check(retry.transcriptions == 1 && retry.reviews == 1 && !recording.isPending)
            check(editor.text.toString() == retry.revised)
        }
        scenario("Closing the keyboard immediately after Stop still saves the recording") {
            val editor = editor(context, "Original.", 9)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.voice.stop()
            session.voice.end()
            check(recording.isSaving)
            session.deliverRecording()
            check(!recording.isSaving && recording.read().contentEquals(session.wav))
            check(session.transcriptions == 0 && editor.text.toString() == "Original.")
        }
        scenario("Closing the keyboard after saving prevents the queued upload") {
            val editor = editor(context, "Original.", 9)
            val session = Session(editorConnection(editor), recording)
            session.voice.start()
            session.voice.stop()
            session.deliverRecording()
            session.voice.end()
            session.worker.drain()
            check(recording.read().contentEquals(session.wav) && session.transcriptions == 0)
        }
        scenario("An editor that rejects replacement keeps its original text") {
            val editor = editor(context, "Original.", 9)
            val connection = object : InputConnectionWrapper(editorConnection(editor), false) {
                override fun setSelection(start: Int, end: Int) = false
            }
            val session = Session(connection, recording)
            session.voice.start()
            session.finish()
            check(editor.text.toString() == "Original." && session.applied.isEmpty())
            check(session.errors == listOf("This field couldn't apply the revised draft."))
            check(recording.isPending)
        }
        return passed
    }
}
