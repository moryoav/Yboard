package com.yboard.keyboard.voice

import android.os.Handler
import android.os.Looper
import com.yboard.keyboard.settings.AiModel
import java.util.concurrent.Executors

interface VoiceRecorder {
    fun start()
    fun stop()
}

interface VoiceDispatcher {
    fun post(task: () -> Unit)
}

class MainVoiceDispatcher : VoiceDispatcher {
    private val handler = Handler(Looper.getMainLooper())
    override fun post(task: () -> Unit) { handler.post(task) }
}

/** Platform boundaries for recording, dispatch, and the two API requests. */
open class VoiceServices {
    open val dispatcher: VoiceDispatcher by lazy { MainVoiceDispatcher() }
    /** Has room for more than one recording: the next one doesn't wait until the last one is written. */
    open val worker by lazy { Executors.newCachedThreadPool() }
    open fun microphone(listener: MicStream.Listener): VoiceRecorder = MicStream(listener)
    open fun transcribe(
        key: String, wav: ByteArray, languages: List<String>, context: String,
        vocabulary: List<String>, pairs: List<Pair<String, String>>,
    ): String = OpenAi.transcribeFile(key, wav, languages, context, vocabulary, pairs)
    open fun review(key: String, draft: VoiceDraft, transcript: String, model: AiModel): String =
        OpenAi.reviewDraft(key, draft, transcript, model)
}
