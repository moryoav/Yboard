package com.yboard.keyboard.voice

import com.yboard.keyboard.settings.AiModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/** Your key and the settings that a recording is sent with. */
internal class VoiceOptions(
    val key: String,
    val languages: List<String>,
    val vocabulary: List<String>,
    val namePairs: List<Pair<String, String>>,
    val model: AiModel,
)

/**
 * Everything you dictated that isn't in a text box yet. This turns recordings into text, also after the keyboard was
 * closed, and keeps each one until it is used or thrown away. To be used on the main thread.
 */
internal class Dictations(
    private val store: DictationStore,
    private val services: () -> VoiceServices,
    private val options: () -> VoiceOptions?,
    /** Called when a recording needs [retry] once there is a connection. */
    private val onOffline: () -> Unit,
) {
    enum class Stage(val status: String) {
        SAVING("Saving…"),
        TRANSCRIBING("Transcribing…"),
        REVIEWING("Reviewing…"),
    }

    private class Unusable(message: String) : Exception(message)

    private val all = TreeMap<Long, Dictation>()
    private val stages = HashMap<Long, Stage>()
    /** Recordings that the phone has no room for. They last as long as the app runs. */
    private val unsaved = ConcurrentHashMap<Long, ByteArray>()
    private val mutableWorking = MutableStateFlow(false)
    val working: StateFlow<Boolean> = mutableWorking.asStateFlow()

    /** Told about each step of a recording and its end, which can have a message for you if you wait for it. */
    var listener: ((id: Long, message: String?) -> Unit)? = null

    init { store.load().forEach { all[it.id] = it } }

    operator fun get(id: Long): Dictation? = all[id]

    /** What is being done with it, or null when it's ready or didn't work. */
    fun stage(id: Long): Stage? = stages[id]

    /** Texts that are ready and recordings to try again, the last one first. */
    val waiting: List<Dictation> get() = all.values.filter { it.id !in stages }.asReversed()

    /** A recording for the box with the text [draft] has ended. [recorded] or [drop] follows. */
    fun begin(draft: VoiceDraft): Long {
        val id = maxOf(System.currentTimeMillis(), if (all.isEmpty()) 0 else all.lastKey() + 1)
        all[id] = Dictation(id, draft)
        stages[id] = Stage.SAVING
        mutableWorking.value = true
        return id
    }

    fun recorded(id: Long, wav: ByteArray) {
        val dictation = all[id] ?: return
        unsaved[id] = wav
        services().worker.execute {
            if (store.saveAudio(id, wav)) unsaved.remove(id)
            process(dictation, byItself = false)
        }
    }

    /** There is no recording after all. */
    fun drop(id: Long) = finish(id, null, null, byItself = true)

    /** Works on it once more, for the box with the text [draft]. */
    fun write(id: Long, draft: VoiceDraft) {
        all[id]?.let { start(it.copy(draft = draft, tries = 0), byItself = false) }
    }

    /** Tries those again that had no connection. */
    fun retry() = all.values.filter(::canRetry).forEach { start(it.copy(tries = it.tries + 1), byItself = true) }

    val retryLater: Boolean get() = all.values.any(::canRetry)

    private fun canRetry(dictation: Dictation) = dictation.offline && dictation.tries < MAX_TRIES && dictation.id !in stages

    fun remove(id: Long) {
        if (id in stages) return
        all.remove(id)
        unsaved.remove(id)
        store.remove(id)
    }

    private fun start(dictation: Dictation, byItself: Boolean) {
        val id = dictation.id
        if (id in stages) return
        val started = dictation.copy(revised = null)
        all[id] = started
        mutableWorking.value = true
        onStage(id, if (started.transcript == null) Stage.TRANSCRIBING else Stage.REVIEWING)
        services().worker.execute { process(started, byItself) }
    }

    private fun onStage(id: Long, stage: Stage) {
        stages[id] = stage
        listener?.invoke(id, null)
    }

    /** On a thread of its own. Each step is on the phone before the next one, so none has to be done or paid twice. */
    private fun process(dictation: Dictation, byItself: Boolean) {
        val id = dictation.id
        val services = services()
        val main = services.dispatcher
        var last = dictation
        try {
            store.save(last)
            val options = options() ?: throw Unusable("Add your OpenAI key first: Yboard → OpenAI")
            val transcript = last.transcript ?: run {
                main.post { onStage(id, Stage.TRANSCRIBING) }
                services.transcribe(options.key, audio(id), options.languages, last.draft.before, options.vocabulary, options.namePairs)
            }
            if (transcript.isBlank()) return main.post { finish(id, null, "No speech was heard.", byItself) }
            last = last.copy(transcript = transcript)
            store.save(last)
            main.post { onStage(id, Stage.REVIEWING) }
            val revised = services.review(options.key, last.draft, transcript, options.model)
            if (revised == last.draft.text) return main.post { finish(id, null, null, byItself) }
            last = last.copy(revised = revised, offline = false)
            if (store.save(last)) store.removeAudio(id)
            val ready = last
            main.post { finish(id, ready, null, byItself) }
        } catch (e: Exception) {
            val failed = last.copy(offline = e is IOException)
            store.save(failed)
            val message = when (e) {
                is Unusable -> e.message
                is IOException -> "Couldn't reach OpenAI. Yboard will try again by itself."
                else -> OpenAi.friendly(e)
            }
            main.post { finish(id, failed, message, byItself) }
        }
    }

    private fun audio(id: Long): ByteArray = unsaved[id] ?: try {
        store.readAudio(id)
    } catch (_: IOException) {
        throw Unusable("Couldn't read the saved recording.")
    }

    /** [result] is null when there is nothing to put in. */
    private fun finish(id: Long, result: Dictation?, message: String?, byItself: Boolean) {
        stages.remove(id)
        mutableWorking.value = stages.isNotEmpty()
        if (result == null) remove(id) else all[id] = result
        // A try that Yboard made by itself is repeated by whoever started it.
        if (result?.offline == true && !byItself) onOffline()
        listener?.invoke(id, message)
    }

    private companion object {
        const val MAX_TRIES = 5
    }
}
