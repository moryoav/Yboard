package com.yboard.keyboard.voice

import android.os.Handler
import android.os.Looper
import com.yboard.keyboard.settings.AiModel
import okhttp3.Call
import java.util.concurrent.Executors

interface VoiceRecorder {
    fun start()
    fun stop()
}

interface VoiceDispatcher {
    fun post(task: () -> Unit)
    fun cancelAll()
}

class MainVoiceDispatcher : VoiceDispatcher {
    private val handler = Handler(Looper.getMainLooper())
    override fun post(task: () -> Unit) { handler.post(task) }
    override fun cancelAll() { handler.removeCallbacksAndMessages(null) }
}

/** Platform boundaries for recording, dispatch, and the two API requests. */
open class VoiceServices {
    open val dispatcher: VoiceDispatcher by lazy { MainVoiceDispatcher() }
    open val worker by lazy { Executors.newSingleThreadExecutor() }
    open fun microphone(listener: MicStream.Listener): VoiceRecorder = MicStream(listener)
    open fun transcribe(
        key: String, wav: ByteArray, languages: List<String>, context: String,
        vocabulary: List<String>, pairs: List<Pair<String, String>>, onCall: (Call) -> Unit,
    ): String = OpenAi.transcribeFile(key, wav, languages, context, vocabulary, pairs, onCall)
    open fun review(key: String, draft: VoiceDraft, transcript: String, model: AiModel, onCall: (Call) -> Unit): String =
        OpenAi.reviewDraft(key, draft, transcript, model, onCall)
}
