package com.yboard.keyboard.voice

/**
 * Dictation in the text box that is open. It records, waits for the text and puts it in, also when you type on in the
 * meantime. Once you leave the box, the text stays in [dictations] instead.
 */
internal class VoiceTyping(
    private val dictations: Dictations,
    private val host: Host,
    services: VoiceServices,
) : MicStream.Listener {
    interface Host {
        /** The text in the box, or null when it can't be read or the box is gone. */
        fun read(): VoiceDraft?
        fun put(edit: VoiceDraft.Edit, now: VoiceDraft): Boolean
        /** Runs [action] now, or as soon as a swipe or another gesture that needs the text as it is has ended. */
        fun whenFree(action: () -> Unit)
        /** [status] null: the strip is free for suggestions. [seconds] is how long you have been recording, if you are. */
        fun onVoiceUi(status: String?, level: Float, seconds: Int?)
        /** The text is in, or there is none, or it stays in [Dictations]. */
        fun onEnded()
        fun showMessage(text: String)
    }

    private val main = services.dispatcher
    private val mic by lazy { services.microphone(this) }

    /** The box as it was when you started to speak. */
    var draft = VoiceDraft("", 0, 0)
        private set
    /** What this waits for. */
    var id: Long? = null
        private set
    var isRecording = false
        private set
    private var levels = 0
    private var stopped = false
    private var typing = false
    private var over = false

    /** Whether the strip shows what is going on. That ends when you type. */
    val showsStatus: Boolean get() = !typing && !over

    fun start() {
        if (!readBox()) return
        isRecording = true
        show()
        mic.start()
    }

    /** Writes the recording [id] again, for this box. */
    fun write(id: Long) {
        if (!readBox()) return
        this.id = id
        dictations.write(id, draft)
    }

    private fun readBox(): Boolean {
        val now = host.read()
        if (now != null) draft = now
        else {
            host.showMessage("Yboard couldn't read the text in this box.")
            end()
        }
        return now != null
    }

    fun stop() {
        stopped = true
        endRecording()
    }

    fun cancel() {
        if (!isRecording) return
        isRecording = false
        mic.stop()
        end()
    }

    /** What you said until now still counts. */
    fun onTyping() {
        endRecording()
        if (!showsStatus) return
        typing = true
        show()
    }

    fun onKeyboardClosed() = endRecording()

    fun onSelectionChanged(start: Int, end: Int) {
        if (!isRecording || start < 0 || end < 0) return
        if (minOf(start, end) == draft.start && maxOf(start, end) == draft.end) return
        // The answer to a key from right before the recording can come late, so look where the cursor is now.
        val now = host.read()
        if (now == null || now.start != draft.start || now.end != draft.end) endRecording()
    }

    /** You went to another box. The text is not for that one. */
    fun leave() {
        endRecording()
        over = true
        host.onVoiceUi(null, 0f, null)
    }

    private fun endRecording() {
        if (!isRecording) return
        isRecording = false
        id = dictations.begin(draft)
        mic.stop()
        show()
    }

    override fun onLevel(level: Float) = main.post {
        levels++
        if (isRecording) show(level)
    }

    override fun onRecordingComplete(wav: ByteArray, message: String?) = main.post {
        endRecording()
        val id = id
        when {
            id == null -> Unit // cancelled
            // You touched the microphone by accident and went on typing.
            !stopped && message == null && Wav.seconds(wav, OpenAi.SAMPLE_RATE) < 1 -> dictations.drop(id)
            else -> {
                if (message != null && !over) host.showMessage(message)
                dictations.recorded(id, wav)
            }
        }
    }

    override fun onRecordingError(message: String) = main.post {
        val id = id
        if (id == null && !isRecording) return@post // cancelled
        if (!over && (isRecording || stopped)) host.showMessage(message)
        isRecording = false
        if (id != null) dictations.drop(id) else end()
    }

    /** Something happened with the recording [id]. */
    fun update(message: String? = null) {
        val id = id ?: return
        if (dictations.stage(id) != null) return show()
        if (dictations[id]?.revised != null) return host.whenFree(::putIn)
        if (message != null) host.showMessage(message)
        end()
    }

    private fun putIn() {
        if (over) return
        val dictation = id?.let { dictations[it] }
        val now = host.read()
        if (dictation?.revised != null && now != null) {
            val edit = dictation.draft.editFor(dictation.revised, now)
            if (edit != null && host.put(edit, now)) dictations.remove(dictation.id)
        }
        end()
    }

    /** Also for a keyboard that has just opened again. */
    fun show(level: Float = 0f) {
        if (over) return
        if (isRecording) host.onVoiceUi("Recording", level, levels * MicStream.LEVEL_MS / 1000)
        else host.onVoiceUi(id?.let(dictations::stage)?.status.takeUnless { typing }, 0f, null)
    }

    private fun end() {
        if (over) return
        over = true
        host.onEnded()
    }
}
