package com.yboard.keyboard.voice

import android.view.inputmethod.InputConnection
import com.yboard.keyboard.settings.AiModel
import okhttp3.Call
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/** One attempt to record or retry dictation in the current editor. */
internal class VoiceTyping(
    private val apiKey: String,
    private val languages: List<String>,
    private val model: AiModel,
    private val host: Host,
    private val recording: PendingVoiceRecording,
    private val vocabulary: List<String> = emptyList(),
    private val namePairs: List<Pair<String, String>> = emptyList(),
    private val selectionStart: Int = -1,
    private val selectionEnd: Int = -1,
    private val services: VoiceServices = VoiceServices(),
) : MicStream.Listener {
    interface Host {
        fun inputConnection(): InputConnection?
        fun onVoiceUi(status: String?, level: Float, recording: Boolean)
        fun onPendingRecordingChanged()
        fun showMessage(text: String)
        fun onDictated(text: String)
    }

    private enum class Phase(val status: String) {
        RECORDING("Recording"),
        SAVING("Saving…"),
        TRANSCRIBING("Transcribing…"),
        REVIEWING("Reviewing…"),
    }

    private val main = services.dispatcher
    private val mic by lazy { services.microphone(this) }
    private val currentCall = AtomicReference<Call?>()
    private var draft: VoiceDraft? = null
    @Volatile private var saveRequested = false
    @Volatile private var phase: Phase? = null
    val isActive: Boolean get() = phase != null

    fun start() {
        if (isActive || recording.isSaving) return
        val snapshot = host.inputConnection()?.let { VoiceDraft.read(it, selectionStart, selectionEnd) }
        if (snapshot == null) {
            host.showMessage("Yboard couldn't read the draft in this field.")
            host.onVoiceUi(null, 0f, false)
            return
        }
        draft = snapshot
        if (recording.isPending) {
            transcribe(snapshot)
        } else {
            show(Phase.RECORDING)
            mic.start()
        }
    }

    fun stop() {
        if (phase != Phase.RECORDING) return
        recording.isSaving = true
        saveRequested = true
        show(Phase.SAVING)
        mic.stop()
    }

    /** Stop editing this field. A recording already being saved can still finish saving. */
    fun end() {
        val previous = phase ?: return
        phase = null
        draft = null
        if (previous == Phase.RECORDING) mic.stop()
        currentCall.getAndSet(null)?.cancel()
        services.worker.shutdownNow()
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
        main.post {
            if (saveRequested) {
                saveRequested = false
                finishSaving(message)
            } else if (phase == Phase.RECORDING) {
                fail(message)
            }
        }
    }

    override fun onRecordingComplete(wav: ByteArray) {
        if (!saveRequested) return
        saveRequested = false
        val error = try {
            recording.save(wav)
            null
        } catch (_: IOException) {
            "Couldn't save the recording on this device."
        }
        main.post { finishSaving(error) }
    }

    private fun finishSaving(error: String?) {
        recording.isSaving = false
        host.onPendingRecordingChanged()
        if (error != null) {
            host.showMessage(error)
            end()
        } else if (phase == Phase.SAVING) {
            transcribe(checkNotNull(draft))
        }
    }

    private fun transcribe(snapshot: VoiceDraft) {
        show(Phase.TRANSCRIBING)
        services.worker.execute { process(snapshot) }
    }

    private fun process(snapshot: VoiceDraft) {
        val wav = try {
            recording.read()
        } catch (_: IOException) {
            main.post { fail("Couldn't read the saved recording.") }
            return
        }
        try {
            val transcript = services.transcribe(apiKey, wav, languages, snapshot.before, vocabulary, namePairs, ::track)
            if (!isActive) return
            if (transcript.isBlank()) {
                main.post {
                    if (isActive) {
                        host.showMessage("No speech was heard.")
                        complete()
                    }
                }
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
            complete()
            return
        }
        draft = null
        connection.beginBatchEdit()
        val applied = try {
            val committed = connection.setSelection(change.start, change.end) && connection.commitText(change.insert, 1)
            if (!committed) connection.setSelection(snapshot.start, snapshot.end)
            else if (snapshot.end == snapshot.text.length) connection.setSelection(revised.length, revised.length)
            committed
        } finally {
            connection.endBatchEdit()
        }
        if (!applied) {
            fail("This field couldn't apply the revised draft.")
            return
        }
        host.onDictated(change.insert)
        complete()
    }

    private fun complete() {
        try {
            recording.remove()
        } catch (_: IOException) {
            host.showMessage("Couldn't remove the saved recording.")
        } finally {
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
