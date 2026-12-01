package com.yboard.keyboard.voice

import android.view.inputmethod.InputConnection
import com.yboard.keyboard.settings.AiModel
import okhttp3.Call
import java.util.concurrent.atomic.AtomicReference

/** One recording and one revision of the editor snapshot captured when the mic starts. */
class VoiceTyping(
    private val apiKey: String,
    private val languages: List<String>,
    private val model: AiModel,
    private val host: Host,
    private val vocabulary: List<String> = emptyList(),
    private val namePairs: List<Pair<String, String>> = emptyList(),
    private val selectionStart: Int = -1,
    private val selectionEnd: Int = -1,
    private val services: VoiceServices = VoiceServices(),
) : MicStream.Listener {
    interface Host {
        fun inputConnection(): InputConnection?
        fun onVoiceUi(status: String?, level: Float, recording: Boolean)
        fun showMessage(text: String)
        fun onDictated(text: String)
    }

    private enum class Phase(val status: String) {
        RECORDING("Recording"),
        STOPPING("Transcribing…"),
        TRANSCRIBING("Transcribing…"),
        REVIEWING("Reviewing…"),
    }

    private val main = services.dispatcher
    private val mic = services.microphone(this)
    private val currentCall = AtomicReference<Call?>()
    private var draft: VoiceDraft? = null
    @Volatile private var phase: Phase? = null
    val isActive: Boolean get() = phase != null

    fun start() {
        if (isActive) return
        val snapshot = host.inputConnection()?.let { VoiceDraft.read(it, selectionStart, selectionEnd) }
        if (snapshot == null) {
            host.showMessage("Yboard couldn't read the draft in this field.")
            host.onVoiceUi(null, 0f, false)
            return
        }
        draft = snapshot
        show(Phase.RECORDING)
        mic.start()
    }

    fun stop() {
        if (phase != Phase.RECORDING) return
        show(Phase.STOPPING)
        mic.stop()
    }

    /** Cancel if the keyboard, editor, or selection changes. Late results cannot edit the new field. */
    fun end() {
        if (!isActive) return
        phase = null
        draft = null
        mic.stop()
        currentCall.getAndSet(null)?.cancel()
        services.worker.shutdownNow()
        main.cancelAll()
        host.onVoiceUi(null, 0f, false)
    }

    fun onSelectionChanged(start: Int, end: Int) {
        val snapshot = draft ?: return
        if (start < 0 || end < 0) return
        if (minOf(start, end) != snapshot.start || maxOf(start, end) != snapshot.end) end()
    }

    override fun onLevel(level: Float) {
        if (phase != Phase.RECORDING) return
        main.post {
            if (phase == Phase.RECORDING) host.onVoiceUi(Phase.RECORDING.status, level, true)
        }
    }

    override fun onRecordingError(message: String) {
        main.post { fail(message) }
    }

    override fun onRecordingComplete(wav: ByteArray) {
        main.post {
            val snapshot = draft ?: return@post
            if (phase != Phase.STOPPING) return@post
            show(Phase.TRANSCRIBING)
            services.worker.execute { process(snapshot, wav) }
        }
    }

    private fun process(snapshot: VoiceDraft, wav: ByteArray) {
        try {
            val transcript = services.transcribe(apiKey, wav, languages, snapshot.before, vocabulary, namePairs, ::track)
            if (!isActive) return
            if (transcript.isBlank()) {
                main.post { fail("No speech was heard.") }
                return
            }
            main.post { if (isActive) show(Phase.REVIEWING) }
            val revised = services.review(apiKey, snapshot, transcript, model, ::track)
            main.post { applyReview(snapshot, revised) }
        } catch (error: Exception) {
            main.post { fail(OpenAi.friendly(error)) }
        }
    }

    private fun track(call: Call) {
        currentCall.set(call)
        if (!isActive) call.cancel()
    }

    private fun applyReview(snapshot: VoiceDraft, revised: String) {
        if (!isActive) return
        val connection = host.inputConnection()
        if (connection == null || VoiceDraft.read(connection, snapshot.start, snapshot.end) != snapshot) {
            fail("The draft changed before dictation was ready.")
            return
        }
        val change = snapshot.changeTo(revised)
        if (change == null) {
            end()
            return
        }
        draft = null
        connection.beginBatchEdit()
        try {
            if (!connection.setSelection(change.start, change.end) || !connection.commitText(change.insert, 1)) {
                connection.setSelection(snapshot.start, snapshot.end)
                host.showMessage("This field couldn't apply the revised draft.")
                return
            }
            if (snapshot.end == snapshot.text.length) connection.setSelection(revised.length, revised.length)
            host.onDictated(change.insert)
        } finally {
            connection.endBatchEdit()
            end()
        }
    }

    private fun show(value: Phase) {
        phase = value
        host.onVoiceUi(value.status, 0f, value == Phase.RECORDING)
    }

    private fun fail(message: String) {
        if (!isActive) return
        host.showMessage(message)
        end()
    }
}
