package com.yboard.keyboard

import android.app.Instrumentation
import android.app.job.JobScheduler
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.text.InputType
import android.view.accessibility.AccessibilityNodeInfo
import com.yboard.keyboard.keyboard.KeyDef
import com.yboard.keyboard.keyboard.KeyType
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.DictationRetryJob
import com.yboard.keyboard.voice.MicStream
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.VoiceDraft
import com.yboard.keyboard.voice.VoiceRecorder
import com.yboard.keyboard.voice.VoiceServices
import com.yboard.keyboard.voice.Wav
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sin

/**
 * Dictation in the real keyboard, with a finger on the strip and real apps behind it. The microphone and OpenAI are
 * stand-ins: nothing is recorded, sent or paid. Needs a dedicated emulator where no dictation waits.
 */
internal class DictationChecks(instrumentation: Instrumentation) : ImeChecks(instrumentation) {
    private val app = instrumentation.targetContext.applicationContext as YboardApp
    private val openAi = StandIn()

    private class StandIn : VoiceServices() {
        @Volatile var realMicrophone = false
        @Volatile var words = SENTENCE
        @Volatile var problem: Exception? = null
        @Volatile var writes: (VoiceDraft, String) -> String = { draft, said ->
            val space = if (draft.before.lastOrNull()?.isWhitespace() == false) " " else ""
            draft.before + space + said + draft.after
        }
        /** It doesn't answer before this is open. */
        @Volatile private var gate = CountDownLatch(0)
        val recordings: MutableList<Double> = Collections.synchronizedList(ArrayList())
        val drafts: MutableList<VoiceDraft> = Collections.synchronizedList(ArrayList())

        fun hold() { gate = CountDownLatch(1) }
        fun answer() = gate.countDown()

        override fun microphone(listener: MicStream.Listener) = if (realMicrophone) super.microphone(listener) else object : VoiceRecorder {
            @Volatile private var listening = false
            override fun start() {
                listening = true
                thread {
                    var heard = 0
                    while (listening) {
                        listener.onLevel(abs(sin(heard / 2.0) * sin(heard / 9.0)).toFloat())
                        heard++
                        SystemClock.sleep(MicStream.LEVEL_MS.toLong())
                    }
                    val samples = heard * MicStream.LEVEL_MS * OpenAi.SAMPLE_RATE / 1000
                    listener.onRecordingComplete(Wav.encode(ByteArray(samples * 2), OpenAi.SAMPLE_RATE))
                }
            }
            override fun stop() { listening = false }
        }
        override fun transcribe(
            key: String, wav: ByteArray, languages: List<String>, context: String,
            vocabulary: List<String>, pairs: List<Pair<String, String>>,
        ): String {
            recordings += Wav.seconds(wav, OpenAi.SAMPLE_RATE)
            gate.await()
            problem?.let { throw it }
            return words
        }
        override fun review(key: String, draft: VoiceDraft, transcript: String, model: AiModel): String {
            drafts += draft
            return writes(draft, transcript)
        }
    }

    // ------------------------------------------------------------ the strip

    private fun ToolbarView.look(name: String): Any? =
        ToolbarView::class.java.getDeclaredField(name).apply { isAccessible = true }.get(this)
    private fun status() = root().toolbar.look("voiceStatus") as String?
    private fun waitingText() = root().toolbar.let { if (it.showingSuggestions) it.look("dictation") as String? else null }

    /** [x] goes from the left end, or from the right one when it's below 0. */
    private fun touchStrip(x: (ToolbarView) -> Float) {
        var point: Pt? = null
        onMain {
            val toolbar = root().toolbar
            val at = IntArray(2).also(toolbar::getLocationOnScreen)
            point = Pt(at[0] + x(toolbar), at[1] + toolbar.height / 2f)
        }
        touch(point!!)
        instrumentation.waitForIdleSync()
    }
    private fun dp(value: Float) = value * app.resources.displayMetrics.density
    private fun touchMicrophone() = touchStrip { it.width - dp(29f) }
    private fun touchCancel() = touchStrip { dp(29f) }
    private fun textSlot(toolbar: ToolbarView, end: String): Float = toolbar.look("textSlot")!!.let { slot ->
        slot.javaClass.getDeclaredField(end).apply { isAccessible = true }.getFloat(slot)
    }
    private fun touchWaitingText() = touchStrip { textSlot(it, "left") + dp(60f) }
    private fun touchDiscard() = touchStrip { textSlot(it, "right") - dp(24f) }

    // ------------------------------------------------------------ what you do

    /** Opens a new box and waits until the keyboard has slid up. */
    private fun open(value: String, inputType: Int = 131073, extras: String = ""): Boolean =
        launch(value, inputType, extras = extras).also { SystemClock.sleep(700) }
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use { fd ->
        FileInputStream(fd.fileDescriptor).use { String(it.readBytes()) }
    }
    private fun press(key: String) { shell("input keyevent $key") }
    private fun type(text: String) = onMain {
        text.forEach { ime.onKey(KeyDef(if (it == ' ') KeyType.SPACE else KeyType.CHAR, it.toString())) }
    }
    private fun speak(ms: Long = 1300) {
        touchMicrophone()
        await("recording") { status() == "Recording" }
        SystemClock.sleep(ms)
    }
    private fun stop() {
        touchMicrophone()
        await("the end of the recording") { status() != "Recording" }
    }
    private fun lowerKeyboard() {
        press("KEYCODE_BACK")
        await("the lowered keyboard") { !ime.isInputViewShown }
    }
    private fun goHome() {
        var left = ""
        onMain { left = ime.currentInputEditorInfo.packageName }
        press("KEYCODE_HOME")
        await("the home screen") { !ime.isInputViewShown && ime.currentInputEditorInfo?.packageName != left }
    }
    /** The text boxes of the app on the screen. */
    private fun boxes(): List<AccessibilityNodeInfo> {
        fun all(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
            if (node == null) emptyList() else listOf(node) + (0 until node.childCount).flatMap { all(node.getChild(it)) }
        return all(instrumentation.uiAutomation.rootInActiveWindow).filter { it.className == "android.widget.EditText" }
    }
    /** Waits until [name] shows both of its text boxes, the ones lower than [top]. */
    private fun twoBoxesOf(name: String, top: Float = 0f): List<AccessibilityNodeInfo> {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (true) {
            SystemClock.sleep(500)
            val found = boxes().filter { it.packageName == name && Rect().also(it::getBoundsInScreen).top > top }
            if (found.size == 2) return found
            check(SystemClock.elapsedRealtime() < deadline) { "Boxes in $name: ${found.size}" }
        }
    }
    private fun touchBox(box: AccessibilityNodeInfo) {
        val place = Rect().also(box::getBoundsInScreen)
        var isOpen = false
        onMain { isOpen = ime.isInputViewShown }
        touch(Pt(place.exactCenterX(), place.top + minOf(place.height() / 2f, dp(24f))))
        await("the keyboard") { ime.isInputViewShown }
        SystemClock.sleep(if (isOpen) 400 else 1000)
    }
    private fun workGoesOnInTheBackground() = shell("dumpsys activity services com.yboard.keyboard/.voice.DictationService")
        .let { "isForeground=true" in it }

    private fun finished() {
        await("nothing left to do") { !app.dictations.working.value && !root().toolbar.voiceBusy }
        SystemClock.sleep(300)
        check(!workGoesOnInTheBackground()) { "The background service didn't end" }
    }
    private fun nothingWaits(whenever: String) = onMain {
        check(app.dictations.waiting.isEmpty()) { "$whenever, this still waits: ${app.dictations.waiting}" }
        check(waitingText() == null) { "$whenever, the strip still shows ${waitingText()}" }
        check(File(app.noBackupFilesDir, "dictations").list().isNullOrEmpty()) { "$whenever, files are left" }
    }
    private fun picture(name: String) { shell("screencap -p /data/local/tmp/dictation-$name.png") }

    fun run(part: String): String {
        Prefs.init(app)
        val saved = Prefs.current
        val key = ApiKeyStore::class.java.getDeclaredField("cached").apply { isAccessible = true }
        val before = app.voiceServices
        var waiting = 0
        onMain { waiting = app.dictations.waiting.size }
        check(waiting == if (part == "ended") 1 else 0) { "$waiting dictations wait on this device" }
        shell("pm grant com.yboard.keyboard android.permission.RECORD_AUDIO")
        try {
            onMain {
                Prefs.update { it.copy(suggestions = true, language = "en", english = true, autoCaps = false) }
                app.voiceServices = openAi
                key.set(null, "stand-in") // only in memory
            }
            return when (part) {
                "open" -> keyboardOpen()
                "leave" -> anotherBox()
                "boxes" -> twoBoxesAndCorrections()
                "page" -> webPage()
                "retry" -> noConnection()
                "phone" -> screenOffAndOtherKeyboard()
                "end" -> endInTheMiddle()
                "ended" -> afterTheEnd()
                else -> error("part: open, leave, boxes, page, retry, phone, end or ended")
            }
        } catch (e: Throwable) {
            picture("stuck")
            throw e
        } finally {
            openAi.answer()
            shell("cmd connectivity airplane-mode disable")
            runCatching { await("the end of the work") { !app.dictations.working.value } }
            onMain {
                app.dictations.waiting.forEach { app.dictations.remove(it.id) }
                app.voiceServices = before
                key.set(null, null)
                Prefs.update { saved }
            }
        }
    }

    // ------------------------------------------------------------ the checks

    /** You stay in the box, so the text goes straight in. */
    private fun keyboardOpen(): String {
        open("")
        speak(4000)
        picture("recording")
        stop()
        await("the text") { draft() == SENTENCE }
        finished()
        nothingWaits("After waiting for the text")

        openAi.realMicrophone = true
        open("")
        touchMicrophone()
        await("sound from the phone's own microphone") { root().toolbar.look("bars") as Int > 3 }
        SystemClock.sleep(2000)
        stop()
        await("the text after the phone's own microphone") { draft() == SENTENCE }
        finished()
        openAi.realMicrophone = false
        check(openAi.recordings.last() in 1.9..3.3) { "Recorded ${openAi.recordings.last()} s instead of 2" }

        openAi.hold()
        speak()
        stop()
        await("the first step") { status() == "Transcribing…" }
        touchCancel() // Nothing is there any more, so nothing opens.
        type("Bye")
        await("suggestions while the text is written") {
            draft() == "$SENTENCE" + "Bye" && status() == null && root().toolbar.voiceBusy && root().toolbar.showingSuggestions
        }
        picture("typing-on")
        openAi.answer()
        await("the text before what was typed") { draft() == "$SENTENCE $SENTENCE Bye" && text() == draft() }
        finished()
        nothingWaits("After typing on")

        // Words at the cursor would be deleted too, so they wait until you pause.
        open("Hi Dana")
        openAi.hold()
        speak()
        stop()
        repeat(4) {
            onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)) }
            openAi.answer()
            SystemClock.sleep(400)
        }
        await("the text after deleting a name") { draft() == "Hi $SENTENCE" }
        finished()

        open("Hi. ")
        speak()
        type("Bye")
        await("the text after typing ended the recording") { draft() == "Hi. $SENTENCE Bye" }
        finished()
        val sent = openAi.recordings.size
        onMain { check(root().toolbar.performAccessibilityAction(R.id.action_voice_input, null) && status() == "Recording") }
        type("!")
        finished()
        onMain { check(draft() == "Hi. $SENTENCE Bye!" && status() == null) { "After an accidental touch: ${draft()}, ${status()}" } }
        check(openAi.recordings.size == sent) { "An accidental touch of the microphone was sent" }

        // The Settings shortcut, whose place × takes, can be hidden.
        for (byAccessibility in listOf(false, true)) {
            onMain { Prefs.update { it.copy(toolbarShortcuts = it.toolbarShortcuts.withVisibility(ToolbarShortcut.MENU, byAccessibility)) } }
            speak(600)
            if (byAccessibility) onMain { check(root().toolbar.performAccessibilityAction(R.id.action_cancel_recording, null)) } else touchCancel()
            await("the end of the cancelled recording") { status() == null }
            finished()
            nothingWaits("After ×")
        }
        check(openAi.recordings.size == sent) { "A cancelled recording was sent" }

        open("Hi. ")
        openAi.hold()
        speak()
        stop()
        lowerKeyboard()
        SystemClock.sleep(500)
        check(workGoesOnInTheBackground()) { "Lowering the keyboard stopped the work" }
        openAi.answer()
        await("the text behind the lowered keyboard") { draft() == "Hi. $SENTENCE" }
        finished()
        touchBox(boxes().first())
        nothingWaits("After lowering the keyboard")
        speak()
        lowerKeyboard()
        await("the text after lowering the keyboard while speaking") { draft() == "Hi. $SENTENCE $SENTENCE" }
        finished()

        // An app that empties its box after sending and starts it again.
        open("Hi. ", extras = "--ei viewId ${0x7F0A0001}")
        openAi.hold()
        speak()
        stop()
        shell("am start -W -n $PROBE -f 0x20000000 --ez sent true")
        await("the emptied box") { draft().isEmpty() }
        openAi.answer()
        await("the text in the emptied box") { draft() == SENTENCE }
        finished()
        nothingWaits("After sending")
        return "Waiting, typing on, lowering the keyboard, accidental touches and × passed"
    }

    /** You left the box, so the text waits above the keys. */
    private fun anotherBox(): String {
        open("Hi Dana")
        openAi.hold()
        speak()
        stop()
        goHome()
        check(workGoesOnInTheBackground()) { "Leaving the app stopped the work" }
        openAi.answer()
        await("a waiting text") { app.dictations.waiting.size == 1 }
        finished()
        open("")
        await("the text above the keys") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        picture("waiting")
        onMain { check(draft().isEmpty()) { "The text went into another box by itself" } }
        type("Hello")
        await("suggestions in place of the waiting text") { draft() == "Hello" && waitingText() == null && root().toolbar.showingSuggestions }
        lowerKeyboard()
        touchBox(boxes().first())
        await("the text above the keys, once the keyboard opens again") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        touchWaitingText()
        await("the text at the cursor") { draft() == "Hello $SENTENCE" }
        nothingWaits("After putting it in")

        // Leaving while you speak counts as Stop.
        speak()
        goHome()
        await("a waiting text") { app.dictations.waiting.size == 1 }
        finished()
        check(open("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        onMain { check(waitingText() == null) { "A password box shows the waiting text" } }
        open("12", InputType.TYPE_CLASS_NUMBER)
        await("the text above the numbers") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        touchWaitingText()
        SystemClock.sleep(500)
        onMain { check(draft() == "12" && waitingText() == SENTENCE) { "A box for numbers: ${draft()}, ${waitingText()}" } }
        open("")
        await("the text above the keys") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        touchDiscard()
        await("nothing above the keys") { waitingText() == null }
        nothingWaits("After throwing it away")
        onMain { check(draft().isEmpty()) }
        return "A text that waits, its use, × and password boxes passed"
    }

    private fun twoBoxesAndCorrections(): String {
        // From one box to the next while the keyboard stays open.
        open("One. ", extras = "--ez two true")
        openAi.hold()
        speak()
        stop()
        val both = boxes()
        check(both.size == 2)
        touchBox(both[1])
        await("the second box") { draft().isEmpty() && status() == null && root().toolbar.voiceBusy }
        type("Two")
        openAi.answer()
        await("the text above the keys, after a pause") { waitingText() == SENTENCE }
        onMain { check(draft() == "Two") { "The text went into the second box by itself: ${draft()}" } }
        // A new one can be spoken while the old one waits, and the waiting one comes back.
        openAi.words = "And bread."
        speak()
        stop()
        await("the new text") { draft() == "Two And bread." }
        await("the old text above the keys") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        touchWaitingText()
        await("both") { draft() == "Two And bread. $SENTENCE" }
        nothingWaits("After both")

        // A spoken correction only fits its own text. Another text is reviewed again.
        openAi.words = "Replace the last word with school."
        openAi.writes = { draft, _ -> draft.text.substringBeforeLast(' ') + " school" }
        open("I'm going to the beach")
        speak()
        goHome()
        open("I'm going to the beach")
        await("the spoken correction") { waitingText() == openAi.words }
        SystemClock.sleep(400)
        touchWaitingText()
        await("the corrected text") { draft() == "I'm going to the school" }
        nothingWaits("After the correction")
        open("I'm going to the beach")
        speak()
        goHome()
        open("Walk to the park")
        await("the spoken correction") { waitingText() == openAi.words }
        SystemClock.sleep(400)
        touchWaitingText()
        await("the correction of the other text") { draft() == "Walk to the school" }
        finished()
        nothingWaits("After the second correction")
        return "Two boxes, a second text while one waits, and spoken corrections passed"
    }

    /** All boxes of a web page look the same to a keyboard. */
    private fun webPage(): String {
        val box = "<textarea rows=3 style=\"width:90%;font-size:24px\"></textarea><br><br>"
        val page = "<meta name=viewport content=\"width=device-width\">$box$box"
        open("")
        shell("am start -S -W -n org.chromium.webview_shell/.WebViewBrowserActivity -a android.intent.action.VIEW -d data:text/html,${android.net.Uri.encode(page)}")
        val onPage = twoBoxesOf("org.chromium.webview_shell", top = dp(120f))
        touchBox(onPage[0])
        speak()
        stop()
        await("the text in the web page") { draft() == SENTENCE }
        finished()
        openAi.hold()
        speak()
        stop()
        touchBox(onPage[1])
        await("the second box of the page") { draft().isEmpty() && status() == null }
        openAi.answer()
        await("the text above the keys") { waitingText() == SENTENCE }
        onMain { check(draft().isEmpty()) { "The text went into the wrong box of the page" } }
        picture("page")
        touchWaitingText()
        await("the text in the second box") { draft() == SENTENCE }
        nothingWaits("On the page")
        openAi.hold()
        speak()
        stop()
        lowerKeyboard()
        openAi.answer()
        await("the text behind the lowered keyboard") { draft() == "$SENTENCE $SENTENCE" }
        finished()

        // Compose, on Yboard's first page. The other box there is for searching.
        shell("am start -W -f 0x10008000 -n com.yboard.keyboard/.ui.MainActivity")
        touchBox(twoBoxesOf("com.yboard.keyboard").last())
        speak()
        stop()
        await("the text in a Compose box") { draft() == SENTENCE }
        finished()
        nothingWaits("In a Compose box")
        return "Two boxes of a web page and a Compose box passed"
    }

    private fun noConnection(): String {
        val jobs = app.getSystemService(JobScheduler::class.java)
        shell("cmd connectivity airplane-mode enable")
        openAi.problem = IOException("offline")
        open("Hi. ")
        speak()
        stop()
        await("the offer to try again") { waitingText() == "Try dictation again" }
        picture("offline")
        onMain { check(draft() == "Hi. " && status() == null && !root().toolbar.voiceBusy) }
        check(jobs.getPendingJob(DictationRetryJob.JOB_ID) != null) { "No other try is planned" }
        touchWaitingText()
        await("the second failure") { openAi.recordings.size == 2 && waitingText() == "Try dictation again" }
        openAi.problem = null
        SystemClock.sleep(400)
        touchWaitingText()
        await("the text after trying again") { draft() == "Hi. $SENTENCE" }
        finished()
        nothingWaits("After trying again")

        // Once the connection is back, it's written without you.
        openAi.problem = IOException("offline")
        speak()
        goHome()
        await("a recording that needs a connection") { app.dictations.retryLater }
        openAi.problem = null
        shell("cmd connectivity airplane-mode disable")
        val took = await("the text, once the phone is online again", timeoutMs = 60_000) { app.dictations.waiting.singleOrNull()?.revised != null }
        open("")
        await("the text above the keys") { waitingText() == SENTENCE }
        SystemClock.sleep(400)
        touchWaitingText()
        await("the text") { draft() == SENTENCE }
        nothingWaits("After the automatic try")
        check(jobs.getPendingJob(DictationRetryJob.JOB_ID) == null) { "Another try is still planned" }
        return "Trying again by hand and by itself (${took / 1000} s after airplane mode) passed"
    }

    private fun screenOffAndOtherKeyboard(): String {
        shell("pm grant com.yboard.keyboard android.permission.POST_NOTIFICATIONS")
        fun notified() = "Writing down what you said" in shell("dumpsys notification --noredact")
        open("Hi. ")
        openAi.hold()
        speak()
        stop()
        press("KEYCODE_SLEEP")
        await("the dark screen") { !app.getSystemService(PowerManager::class.java).isInteractive }
        SystemClock.sleep(4000)
        check(workGoesOnInTheBackground()) { "The dark screen stopped the work" }
        SystemClock.sleep(8000)
        check(workGoesOnInTheBackground() && notified()) { "No notification after 12 seconds" }
        openAi.answer()
        await("a waiting text") { app.dictations.waiting.size == 1 }
        finished()
        check(!notified()) { "The notification is still there" }
        press("KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        await("the text above the keys, in the same box") { ime.isInputViewShown && waitingText() == SENTENCE }
        SystemClock.sleep(1000)
        touchWaitingText()
        await("the text") { draft() == "Hi. $SENTENCE" }
        nothingWaits("After the dark screen")

        openAi.hold()
        speak()
        shell("ime set com.android.inputmethod.latin/.LatinIME")
        SystemClock.sleep(1500)
        openAi.answer()
        await("a waiting text without the keyboard") { app.dictations.waiting.singleOrNull()?.revised != null }
        shell("ime set com.yboard.keyboard/.ime.YboardIME")
        SystemClock.sleep(1000)
        open("")
        await("the text above the keys, once Yboard is the keyboard again") { waitingText() == SENTENCE }
        touchDiscard()
        nothingWaits("After another keyboard")

        val turnsByItself = shell("settings get system accelerometer_rotation").trim()
        try {
            shell("settings put system accelerometer_rotation 0")
            speak()
            shell("settings put system user_rotation 1")
            await("the text after turning the phone") { app.dictations.waiting.singleOrNull()?.revised != null || draft() == SENTENCE }
            SystemClock.sleep(1500)
            picture("turned")
        } finally {
            shell("settings put system user_rotation 0")
            shell("settings put system accelerometer_rotation $turnsByItself")
        }
        return "Dark screen, notification, another keyboard and turning the phone passed"
    }

    /** Android ends Yboard while the text is written. This check ends with it, and [afterTheEnd] goes on. */
    private fun endInTheMiddle(): String {
        open("Hi. ")
        openAi.hold()
        speak()
        stop()
        await("the first step") { status() == "Transcribing…" }
        android.os.Process.killProcess(android.os.Process.myPid())
        return "never"
    }

    private fun afterTheEnd(): String {
        onMain { app.dictations.waiting.single().let { check(it.draft.text == "Hi. " && it.revised == null) { "$it" } } }
        open("")
        await("the offer to try again") { waitingText() == "Try dictation again" }
        SystemClock.sleep(400)
        touchWaitingText()
        await("the text") { draft() == SENTENCE }
        finished()
        nothingWaits("After the end of the app")
        check(openAi.recordings.single() in 1.0..2.5) { "The recording has ${openAi.recordings} s" }
        return "A recording survived the end of the app"
    }

    private companion object {
        const val SENTENCE = "See you at eight."
        const val PROBE = "com.yboard.keyboard.probe/com.yboard.keyboard.test.EditorProbeActivity"
    }
}
