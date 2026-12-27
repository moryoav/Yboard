package com.yboard.keyboard

import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.text.EditorPolicy
import com.yboard.keyboard.voice.Dictation
import com.yboard.keyboard.voice.DictationStore
import com.yboard.keyboard.voice.Dictations
import com.yboard.keyboard.voice.MicStream
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.VoiceDispatcher
import com.yboard.keyboard.voice.VoiceDraft
import com.yboard.keyboard.voice.VoiceOptions
import com.yboard.keyboard.voice.VoiceRecorder
import com.yboard.keyboard.voice.VoiceServices
import com.yboard.keyboard.voice.VoiceTyping
import com.yboard.keyboard.voice.Wav
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit

/** Dictation from the microphone to the text box, with stand-ins for both and for OpenAI. */
class DictationTest {
    @get:Rule val phone = TemporaryFolder()

    // ------------------------------------------------------------ stand-ins

    /** Runs nothing until it's told to. */
    private class Tasks : AbstractExecutorService(), VoiceDispatcher {
        private val tasks = ArrayDeque<() -> Unit>()
        override fun post(task: () -> Unit) { tasks += task }
        override fun execute(task: Runnable) { tasks += task::run }
        fun next(): Boolean = tasks.removeFirstOrNull()?.also { it() } != null
        override fun shutdown() = Unit
        override fun shutdownNow() = mutableListOf<Runnable>()
        override fun isShutdown() = false
        override fun isTerminated() = false
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    /** A text box. In [marked], | is the cursor or [ ] the selection. */
    private class Box(marked: String) : VoiceTyping.Host {
        private var draft = parse(marked)
        var isOpen = true
        var refuses = false
        val shown = mutableListOf<String?>()
        val messages = mutableListOf<String>()
        var ended = 0
        /** What waits for a finger to leave the keys. */
        var held: (() -> Unit)? = null
        var fingerDown = false

        val marked get() = mark(draft)
        fun type(words: String) { draft = draft.edited(VoiceDraft.Change(draft.start, draft.end, words)) }
        fun become(marked: String) { draft = parse(marked) }

        override fun read() = draft.takeIf { isOpen }
        override fun put(edit: VoiceDraft.Edit, now: VoiceDraft): Boolean {
            assertEquals(read(), now)
            if (!refuses) draft = draft.edited(edit)
            return !refuses
        }
        override fun whenFree(action: () -> Unit) { if (fingerDown) held = action else action() }
        override fun onVoiceUi(status: String?, level: Float, seconds: Int?) {
            assertEquals(status == "Recording", seconds != null)
            if (shown.isEmpty() || shown.last() != status) shown += status
        }
        override fun onEnded() { ended++ }
        override fun showMessage(text: String) { messages += text }
    }

    /** Yboard while it runs. [phone] is what stays when it ends. */
    private inner class Yboard {
        private val main = Tasks()
        private val worker = Tasks()
        var hasKey = true
        var hear: () -> String = { "See you at eight." }
        var write: (VoiceDraft, String) -> String = { draft, words -> draft.before + words + draft.after }
        var transcriptions = 0
        var reviews = 0
        var retriesPlanned = 0
        lateinit var microphone: MicStream.Listener
        var listening = false
        var voice: VoiceTyping? = null

        private val services = object : VoiceServices() {
            override val dispatcher get() = main
            override val worker get() = this@Yboard.worker
            override fun microphone(listener: MicStream.Listener) = object : VoiceRecorder {
                override fun start() { microphone = listener; listening = true }
                override fun stop() { listening = false }
            }
            override fun transcribe(
                key: String, wav: ByteArray, languages: List<String>, context: String,
                vocabulary: List<String>, pairs: List<Pair<String, String>>,
            ): String {
                assertTrue(wav.size > Wav.HEADER_BYTES)
                transcriptions++
                return hear()
            }
            override fun review(key: String, draft: VoiceDraft, transcript: String, model: AiModel): String {
                reviews++
                return write(draft, transcript)
            }
        }

        val dictations = Dictations(
            DictationStore(File(phone.root, "dictations"), older = File(phone.root, "pending-dictation.wav")),
            services = { services },
            options = { if (hasKey) VoiceOptions("key", listOf("en", "he"), emptyList(), emptyList(), AiModel("gpt-6-luna", "high")) else null },
            onOffline = { retriesPlanned++ },
        ).apply { listener = { id, message -> voice?.takeIf { it.id == id }?.update(message) } }

        fun listen(box: Box) = VoiceTyping(dictations, box, services).also { voice = it; it.start() }
        fun retry(id: Long, box: Box) = VoiceTyping(dictations, box, services).also { voice = it; it.write(id) }

        fun recorded(seconds: Double = 3.0) = microphone.onRecordingComplete(wav(seconds))

        /** Until nothing is left to do. */
        fun work() { while (main.next() || worker.next()) Unit }

        /** Speaks into [box], taps Stop, and waits until everything is done. */
        fun dictate(box: Box) {
            listen(box).stop()
            recorded()
            work()
        }
    }

    // ------------------------------------------------- where the words go

    @Test fun wordsYouTypeAfterStopStayAfterTheDictatedOnes() {
        fun check(start: String, revised: String, now: String, expected: String?) {
            val before = parse(now)
            assertEquals("$start -> $revised, but now $now", expected, parse(start).editFor(revised, before)?.let { mark(before.edited(it)) })
        }
        // Nothing typed.
        check("Hi |", "Hi there.", "Hi |", "Hi there.|")
        check("Bring | for tomorrow", "Bring bread for tomorrow", "Bring | for tomorrow", "Bring bread| for tomorrow")
        check("I like [milk].", "I like bread.", "I like [milk].", "I like bread|.")
        // Typed on where the dictation goes.
        check("Hi |", "Hi see you at eight.", "Hi Dana|", "Hi see you at eight. Dana|")
        check("Hi|", "Hi there", "Hi Dana|", "Hi there Dana|")
        check("Hi|", "Hi there", "Hi.|", "Hi there.|")
        check("Bring| for tomorrow", "Bring bread for tomorrow", "Bring milk| for tomorrow", "Bring bread milk| for tomorrow")
        check("שלום |", "שלום נתראה בשמונה.", "שלום דנה|", "שלום נתראה בשמונה. דנה|")
        check("Hi |", "Hi see you.", "Hi [Dana]", "Hi see you. [Dana]")
        check("Hi Dana|", "Hi Dana, see you.", "Hi [Dana]", "Hi [Dana], see you.")
        check("I like [milk]", "I like bread", "I like tea|", "I like bread tea|")
        check("I like [milk]", "I like bread", "I like milk and|", "I like bread and|")
        // A spoken correction, and typed on.
        check("I'm going to the beach|", "I'm going to school", "I'm going to the beach and|", "I'm going to school and|")
        check("I'm going to the beach|", "I'm going to school", "I'm going to the beachy|", "I'm going to school y|")
        check("One two three|", "One two four", "Zero |One two three", "Zero |One two four")
        check("Hi| there", "Hi you there", "Hi|there", "Hi you |there")
        check("there|", "where", "tere|", "were|")
        // Deleted what stands in front of the place, or what the correction replaces.
        check("Hi Dana |", "Hi Dana see you.", "Hi Dana|", "Hi Dana see you.|")
        check("Hi Dana |", "Hi Dana see you.", "Hi Dan|", "Hi Dan see you.|")
        check("Hi Dana |", "Hi Dana see you.", "Hi Tom|", "Hi Tom see you.|")
        check("Hi Dana |", "Hi Dana see you.", "Hi |", "Hi see you.|")
        check("Hi Dana |", "Hi Dana, see you.", "Hi Dana|", "Hi Dana, see you.|")
        check("One (two)|", "One (two), three", "One (two|", "One (two, three|")
        check("I'm going to the beach|", "I'm going to school", "I'm going to the |", "I'm going to school|")
        check("One two three|", "One two four", "One two tree|", "One two four|")
        check("Dana|", "Dani", "x Dana|", "x Dani|")
        // The message was sent before the text was ready.
        check("Hi|", "Hi there", "|", "there|")
        check("Hi there. |", "Hi there. See you.", "|", "See you.|")
        // Both changed the same word.
        check("One two three|", "One two four", "One two threw|", null)
        check("I'm going to the beach|", "I'm going to school", "|", null)
        // Your next key would delete the new words.
        check("Hi Dana|", "Hi Dana, see you.", "[Hi Dana]", "[Hi Dana], see you.")
        check("Hi| Dana", "Hi there Dana", "[Hi Dana]", null)
        // Nothing to change.
        check("Hi|", "Hi", "Hi Dana|", null)
    }

    @Test fun wordsForAnotherBoxGetTheSpacesTheyNeedThere() {
        fun check(box: String, words: String, expected: String) =
            assertEquals(expected, mark(parse(box).let { it.edited(it.insertion(words)) }))
        check("|", "See you.", "See you.|")
        check("Hello|", "see you", "Hello see you|")
        check("Hello |", "see you", "Hello see you|")
        check("Hello\n|", "See you", "Hello\nSee you|")
        check("Hello|world", "see you", "Hello see you |world")
        check("Hello|, Dana", "you", "Hello you|, Dana")
        check("Hello|", ", and you", "Hello, and you|")
        check("(|)", "see you", "(see you|)")
        check("ב-|", "8 בערב", "ב-8 בערב|")
        check("Take [this] now", "that", "Take that| now")
    }

    @Test fun aWaitingTextFitsTheBoxYouPutItIn() {
        fun check(start: String, revised: String, now: String, expected: String?) {
            val box = parse(now)
            val edit = Dictation(1, parse(start), "words", revised).editIn(box)
            assertEquals("$start -> $revised in $now", expected, edit?.let { mark(box.edited(it)) })
        }
        // Back in the same text, also when the cursor is somewhere else by now.
        check("Bring | for tomorrow", "Bring bread for tomorrow", "Bring  for tomorrow|", "Bring bread| for tomorrow")
        check("I'm going to the beach|", "I'm going to school", "I'm going to the beach|", "I'm going to school|")
        // The rest of a sentence, somewhere else.
        check("Hi Dana|", "Hi Dana, see you at eight", "|", "See you at eight|")
        check("Hi Dana |", "Hi Dana, see you at eight", "|", "See you at eight|")
        check("Hi Dana|", "Hi Dana, see you at eight", "Good.|", "Good. See you at eight|")
        check("Hi Dana|", "Hi Dana, see you at eight", "Well,|", "Well, see you at eight|")
        check("|", "see you at eight", "|", "see you at eight|")
        check("היי|", "היי, נתראה בשמונה", "מעולה.|", "מעולה. נתראה בשמונה|")
        // A correction needs its own text. An empty box gets all of it.
        check("I'm going to the beach|", "I'm going to school", "|", "I'm going to school|")
        check("I'm going to the beach|", "I'm going to school", "Something else|", null)
        check("I'm going to the beach|", "I'm going to school", "I'm going to the beach now|", "I'm going to school now|")
    }

    @Test fun onlyTheDictatedWordsAreShownWhileTheyWait() {
        fun words(start: String, revised: String?) = Dictation(1, parse(start), "words", revised).words
        assertEquals("See you.", words("|", "See you."))
        assertEquals("see you at eight", words("Hi Dana|", "Hi Dana, see you at eight"))
        assertEquals("see you at eight", words("Hi Dana |", "Hi Dana, see you at eight"))
        assertEquals("bread", words("Bring [milk] tomorrow", "Bring bread tomorrow"))
        assertNull(words("I'm going to the beach|", "I'm going to school"))
        assertNull(words("Hi|", null))
        assertNull(words("Bring [milk]", "Bring "))
    }

    @Test fun onlyWholeWordsAreLearned() {
        fun learned(start: String, revised: String) = parse(start).let { it.wordsAfter(it.changeTo(revised)!!) }
        assertEquals("euros", learned("5000 dollars|", "5000 euros"))
        assertEquals("school", learned("I'm at the shore|", "I'm at the school"))
        assertEquals("See you.", learned("|", "See you."))
        assertEquals("", learned("Hi there|", "Hi "))
    }

    // ------------------------------------------------- one recording

    @Test fun waitingWithTheKeyboardOpenPutsTheTextIn() {
        val app = Yboard()
        val box = Box("Hi. |")
        app.listen(box)
        repeat(20) { app.microphone.onLevel(0.5f) }
        app.work()
        assertEquals(listOf<String?>("Recording"), box.shown)
        app.voice!!.stop()
        assertFalse(app.listening)
        app.recorded()
        app.work()
        assertEquals("Hi. See you at eight.|", box.marked)
        assertEquals(listOf("Recording", "Saving…", "Transcribing…", "Reviewing…"), box.shown)
        assertEquals(1, box.ended)
        assertNothingIsLeft(app)
        assertEquals(listOf(1, 1), listOf(app.transcriptions, app.reviews))
    }

    @Test fun typingOnFreesTheStripAndTheTextStillComes() {
        val app = Yboard()
        val box = Box("Hi. |")
        app.listen(box).stop()
        app.voice!!.onTyping()
        assertFalse(app.voice!!.showsStatus)
        assertNull(box.shown.last())
        box.type("Bye.")
        app.recorded()
        app.work()
        assertNull(box.shown.last())
        assertEquals("Hi. See you at eight. Bye.|", box.marked)
        assertNothingIsLeft(app)
    }

    @Test fun typingOrClosingTheKeyboardWhileYouSpeakCountsAsStop() {
        val interruptions = listOf<(VoiceTyping) -> Unit>({ it.onTyping() }, { it.onKeyboardClosed() })
        for (interrupt in interruptions) {
            val app = Yboard()
            val box = Box("|")
            interrupt(app.listen(box))
            assertFalse(app.listening)
            app.recorded()
            app.work()
            assertEquals("See you at eight.|", box.marked)
        }
    }

    @Test fun touchingTheMicrophoneByAccidentLeavesNothing() {
        val app = Yboard()
        val box = Box("|")
        app.listen(box).onTyping()
        app.recorded(seconds = 0.4)
        app.work()
        assertEquals(0, app.transcriptions)
        assertEquals(1, box.ended)
        assertTrue(box.messages.isEmpty())
        assertNothingIsLeft(app)
        // A short one that you ended yourself is meant.
        app.listen(box).stop()
        app.recorded(seconds = 0.4)
        app.work()
        assertEquals("See you at eight.|", box.marked)
    }

    @Test fun cancelThrowsTheRecordingAwayUnsent() {
        val app = Yboard()
        val box = Box("|")
        app.listen(box).cancel()
        app.recorded()
        app.microphone.onRecordingError("Late")
        app.work()
        assertEquals(0, app.transcriptions)
        assertTrue(box.messages.isEmpty())
        assertNothingIsLeft(app)
    }

    @Test fun movingTheCursorEndsTheRecordingButALateAnswerToAKeyDoesNot() {
        val app = Yboard()
        val box = Box("Hi |")
        val voice = app.listen(box)
        voice.onSelectionChanged(2, 2)
        assertTrue(voice.isRecording)
        box.become("|Hi ")
        voice.onSelectionChanged(0, 0)
        assertFalse(voice.isRecording)
        app.recorded()
        app.work()
        assertEquals("|Hi See you at eight.", box.marked)
    }

    @Test fun aMicrophoneThatStopsKeepsWhatItHeard() {
        val app = Yboard()
        val box = Box("|")
        app.listen(box)
        app.microphone.onRecordingComplete(wav(2.0), "The microphone stopped working.")
        app.work()
        assertEquals("See you at eight.|", box.marked)
        assertEquals(listOf("The microphone stopped working."), box.messages)
        app.listen(box)
        app.microphone.onRecordingError("Couldn't open the microphone.")
        app.work()
        assertEquals("Couldn't open the microphone.", box.messages.last())
        assertEquals(2, box.ended)
        assertNothingIsLeft(app)
    }

    @Test fun silenceAndAnUnchangedTextLeaveNothing() {
        val app = Yboard()
        val box = Box("Hi|")
        app.hear = { "  " }
        app.dictate(box)
        assertEquals(listOf("No speech was heard."), box.messages)
        assertEquals(0, app.reviews)
        app.hear = { "Never mind." }
        app.write = { draft, _ -> draft.text }
        app.dictate(box)
        assertEquals("Hi|", box.marked)
        assertEquals(1, box.messages.size)
        assertEquals(2, box.ended)
        assertNothingIsLeft(app)
    }

    // ------------------------------------------------- texts that wait

    @Test fun aTextForABoxYouLeftWaits() {
        for (leaveEarly in listOf(true, false)) {
            val app = Yboard()
            val box = Box("Hi. |")
            app.listen(box)
            if (!leaveEarly) app.voice!!.stop()
            app.voice!!.leave()
            app.voice = null
            assertNull(box.shown.last())
            assertTrue(app.dictations.working.value)
            assertTrue(app.dictations.waiting.isEmpty())
            app.recorded()
            app.work()
            assertFalse(app.dictations.working.value)
            assertEquals("Hi. |", box.marked)
            assertTrue(box.messages.isEmpty())
            assertEquals("See you at eight.", app.dictations.waiting.single().words)
            app.dictations.remove(app.dictations.waiting.single().id)
            assertNothingIsLeft(app)
        }
    }

    @Test fun aBoxThatDoesNotTakeTheTextLeavesItWaiting() {
        val refusing = Box("Hi. |").apply { refuses = true }
        val changed = Box("One two three|")
        for (box in listOf(refusing, changed)) {
            val app = Yboard()
            val others = app.dictations.waiting.size
            if (box == changed) app.write = { _, _ -> "One two four" }
            app.listen(box).stop()
            if (box == changed) box.become("One two threw|")
            app.recorded()
            app.work()
            assertEquals(1, box.ended)
            assertEquals(others + 1, app.dictations.waiting.size)
        }
    }

    @Test fun theTextWaitsForAFingerThatIsStillTyping() {
        val app = Yboard()
        val box = Box("Hi. |").apply { fingerDown = true }
        app.dictate(box)
        assertEquals("Hi. |", box.marked)
        box.type("Bye.")
        box.held!!()
        assertEquals("Hi. See you at eight. Bye.|", box.marked)
        // Left before the finger was up.
        val next = Box("|").apply { fingerDown = true }
        app.dictate(next)
        app.voice!!.leave()
        next.held!!()
        assertEquals("|", next.marked)
        assertEquals(1, app.dictations.waiting.size)
    }

    @Test fun waitingTextsAndRecordingsSurviveARestart() {
        val app = Yboard()
        app.dictate(Box("Hi. |").apply { refuses = true })
        app.hear = { throw OpenAi.ApiError(500, "Busy") }
        app.dictate(Box("|"))
        val later = Yboard()
        assertEquals(app.dictations.waiting, later.dictations.waiting)
        val (failed, ready) = later.dictations.waiting
        assertEquals("See you at eight.", ready.words)
        assertNull(failed.revised)
        assertEquals(setOf("${failed.id}.json", "${failed.id}.wav", "${ready.id}.json"), filesOnThePhone().toSet())
        val box = Box("Good. |")
        later.retry(failed.id, box)
        later.work()
        assertEquals("Good. See you at eight.|", box.marked)
        assertEquals(listOf(ready), later.dictations.waiting)
    }

    @Test fun aSecondTryOnlyRepeatsWhatIsMissing() {
        val app = Yboard()
        val box = Box("|")
        app.write = { _, _ -> throw OpenAi.ApiError(500, "Busy") }
        app.dictate(box)
        assertEquals(listOf("OpenAI: Busy"), box.messages)
        val later = Yboard()
        later.retry(later.dictations.waiting.single().id, box)
        assertEquals("Reviewing…", box.shown.last())
        later.work()
        assertEquals(listOf(0, 1), listOf(later.transcriptions, later.reviews))
        assertEquals("See you at eight.|", box.marked)
        assertNothingIsLeft(later)
    }

    @Test fun withoutAConnectionYboardTriesAgainByItself() {
        val app = Yboard()
        val box = Box("|")
        app.hear = { throw IOException("offline") }
        app.dictate(box)
        assertEquals(1, app.retriesPlanned)
        assertTrue(app.dictations.retryLater)
        assertEquals(1, box.messages.size)
        // Still none. Whoever tries again plans the next one.
        app.dictations.retry()
        assertTrue(app.dictations.waiting.isEmpty())
        app.work()
        assertEquals(1, app.retriesPlanned)
        assertTrue(app.dictations.retryLater)
        // After a restart of the phone it's back.
        val later = Yboard()
        later.dictations.retry()
        later.work()
        assertFalse(later.dictations.retryLater)
        assertEquals("See you at eight.", later.dictations.waiting.single().words)
        assertEquals("|", box.marked)
    }

    @Test fun anAutomaticTryThatThePhoneEndedIsRepeated() {
        val app = Yboard()
        app.hear = { throw IOException("offline") }
        app.dictate(Box("|"))
        app.hear = { throw Error("The phone ends Yboard") }
        app.dictations.retry()
        assertTrue(runCatching { app.work() }.isFailure)
        val later = Yboard()
        assertTrue(later.dictations.retryLater)
        later.dictations.retry()
        later.work()
        assertFalse(later.dictations.retryLater)
        assertEquals(2, later.dictations.waiting.single().tries)
        assertFalse(Yboard().dictations.retryLater)
    }

    @Test fun automaticTriesEndButYoursDoNot() {
        val app = Yboard()
        app.hear = { throw IOException("offline") }
        app.dictate(Box("|"))
        var tries = 0
        while (app.dictations.retryLater) { app.dictations.retry(); app.work(); tries++ }
        assertEquals(5, tries)
        val box = Box("|")
        app.retry(app.dictations.waiting.single().id, box)
        app.work()
        assertEquals(2, app.retriesPlanned)
        assertTrue(app.dictations.retryLater)
    }

    @Test fun aRefusalByOpenAiOrAMissingKeyIsNotRepeatedByItself() {
        val app = Yboard()
        val box = Box("|")
        app.hear = { throw OpenAi.ApiError(401, "Wrong key") }
        app.dictate(box)
        app.hasKey = false
        app.retry(app.dictations.waiting.single().id, box)
        app.work()
        assertEquals("Add your OpenAI key first: Yboard → OpenAI", box.messages.last())
        assertFalse(app.dictations.retryLater)
        assertEquals(0, app.retriesPlanned)
        app.hasKey = true
        app.hear = { "Hello." }
        app.retry(app.dictations.waiting.single().id, box)
        app.work()
        assertEquals("Hello.|", box.marked)
    }

    @Test fun youCanDictateAgainWhileTheLastOneIsWritten() {
        val app = Yboard()
        val left = Box("|")
        app.listen(left).stop()
        app.recorded()
        app.voice!!.leave()
        val box = Box("|")
        app.listen(box).stop()
        app.recorded()
        app.work()
        assertEquals("See you at eight.|", box.marked)
        assertEquals("|", left.marked)
        assertTrue(app.dictations.waiting.single().id < app.voice!!.id!!)
    }

    @Test fun aRecordingOfAnOlderVersionIsTakenOver() {
        File(phone.root, "pending-dictation.wav").writeBytes(wav(2.0))
        val app = Yboard()
        val waiting = app.dictations.waiting.single()
        assertNull(waiting.revised)
        assertEquals(listOf("${waiting.id}.wav"), filesOnThePhone())
        assertFalse(File(phone.root, "pending-dictation.wav").exists())
        val box = Box("Hi. |")
        app.retry(waiting.id, box)
        app.work()
        assertEquals("Hi. See you at eight.|", box.marked)
        assertNothingIsLeft(app)
    }

    @Test fun damagedFilesDoNoHarm() {
        val folder = File(phone.root, "dictations").apply { mkdirs() }
        File(folder, "5.wav").writeBytes(wav(2.0))
        File(folder, "5.json").writeText("{\"text\":\"Hi")
        File(folder, "6.json").writeText("{\"text\":\"Hi\",\"start\":9,\"end\":9,\"offline\":false,\"tries\":0}")
        File(folder, "7.json").writeText("""{"text":"Hi","start":2,"end":2,"offline":false,"tries":0}""")
        File(folder, "8.wav.tmp").writeBytes(ByteArray(9))
        File(folder, "notes.txt").writeText("")
        val app = Yboard()
        assertEquals(listOf(Dictation(5)), app.dictations.waiting)
        assertEquals(setOf("5.wav", "5.json", "notes.txt"), filesOnThePhone().toSet())
    }

    @Test fun aFullPhoneStillWritesWhatYouSaid() {
        File(phone.root, "dictations").writeText("There is a file where the folder should be, so nothing can be saved.")
        val app = Yboard()
        val box = Box("|")
        app.hear = { throw IOException("offline") }
        app.dictate(box)
        app.hear = { "Hello." }
        app.retry(app.dictations.waiting.single().id, box)
        app.work()
        assertEquals("Hello.|", box.marked)
    }

    // ------------------------------------------------- the same box or not

    @Test fun onlyABoxWithItsOwnViewIsSurelyTheSame() {
        val message = 0x4001 or 0x20000 // sentences, more than one line
        val webPage = message or 0xA0
        assertTrue(EditorPolicy.ownView(0x7F0A0123, message, "Message"))
        assertFalse(EditorPolicy.ownView(0x7F0A0123, message, null)) // Firefox
        assertFalse(EditorPolicy.ownView(0x7F0A0123, webPage, "Search"))
        assertFalse(EditorPolicy.ownView(-1, message, "Message")) // Compose
        assertFalse(EditorPolicy.ownView(12, message, "Message"))
    }

    // ------------------------------------------------- helpers

    private fun filesOnThePhone() = File(phone.root, "dictations").list().orEmpty().toList()

    private fun assertNothingIsLeft(app: Yboard) {
        assertTrue(app.dictations.waiting.isEmpty())
        assertFalse(app.dictations.working.value)
        assertEquals(emptyList<String>(), filesOnThePhone())
    }

    private companion object {
        fun wav(seconds: Double) = Wav.encode(ByteArray((seconds * OpenAi.SAMPLE_RATE).toInt() * 2) { 5 }, OpenAi.SAMPLE_RATE)

        fun parse(marked: String): VoiceDraft {
            val start = marked.indexOfFirst { it in "|[" }
            val end = marked.indexOf(']').let { if (it < 0) start else it - 1 }
            return VoiceDraft(marked.filterNot { it in "|[]" }, start, end)
        }

        fun mark(draft: VoiceDraft) =
            if (draft.start == draft.end) "${draft.before}|${draft.after}" else "${draft.before}[${draft.selected}]${draft.after}"

        fun VoiceDraft.edited(change: VoiceDraft.Change) =
            (change.start + change.insert.length).let { edited(VoiceDraft.Edit(change, it, it)) }

        fun VoiceDraft.edited(edit: VoiceDraft.Edit) =
            VoiceDraft(text.replaceRange(edit.change.start, edit.change.end, edit.change.insert), edit.from, edit.to)
    }
}
