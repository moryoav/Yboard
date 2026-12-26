package com.yboard.keyboard

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.widget.ListView
import android.widget.TextView
import com.yboard.keyboard.ime.TypingDiagnostics
import com.yboard.keyboard.ime.YboardIME
import com.yboard.keyboard.keyboard.EmojiPanel
import com.yboard.keyboard.keyboard.KeyDef
import com.yboard.keyboard.keyboard.KeyType
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.KeyboardView
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.settings.ToolbarShortcuts
import com.yboard.keyboard.text.EmojiLook
import com.yboard.keyboard.text.EmojiSearch
import com.yboard.keyboard.text.FingerMap
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.text.SentenceContext
import com.yboard.keyboard.text.Suggester
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.ui.MainActivity
import com.yboard.keyboard.ui.Setup
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.Wav
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Real service, separate app editor and actual local model. Synthetic text only. */
internal class PredictionImeChecks(private val instrumentation: Instrumentation) {
    private lateinit var ime: YboardIME
    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { try { block() } catch (error: Throwable) { failure = error } }
        failure?.let { throw it }
    }
    private fun field(name: String) = YboardIME::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST") private fun slots() = field("slotWords").get(ime) as List<String>
    private fun root() = field("root").get(ime) as KeyboardRootView
    private fun keyboard() = root().keyboard
    private fun pendingSwipes() = (field("pendingSwipes").get(ime) as Collection<*>).size
    private fun text() = ime.currentInputConnection?.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString().orEmpty()
    private fun draft() = text() + ime.currentInputConnection.getTextAfterCursor(SentenceContext.READ_LIMIT, 0)?.toString().orEmpty()
    private fun tapToolbar(x: Float, toolbar: ToolbarView = root().toolbar) {
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, toolbar.height / 2f, 0)
            try { check(toolbar.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    private fun suggestionCenters(toolbar: ToolbarView): Map<Int, Float> {
        val slotAt = ToolbarView::class.java.getDeclaredMethod("slotAt", java.lang.Float.TYPE).apply { isAccessible = true }
        return (0 until toolbar.width step 4).groupBy { slotAt.invoke(toolbar, it.toFloat()) as Int }
            .filterKeys { it >= 0 }.mapValues { (_, pixels) -> (pixels.first() + pixels.last()) / 2f }
    }

    private fun touchGlide(word: String, beforeLift: () -> Unit = {}) {
        val keyboard = keyboard()
        val method = KeyboardView::class.java.getDeclaredMethod("keyCenters").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val centers = method.invoke(keyboard) as Map<Char, Pt>
        val started = SystemClock.uptimeMillis()
        fun send(action: Int, point: Pt) {
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
            try { check(keyboard.onTouchEvent(event)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, centers.getValue(word.first()))
        word.drop(1).forEach { send(MotionEvent.ACTION_MOVE, centers.getValue(it)) }
        beforeLift()
        send(MotionEvent.ACTION_UP, centers.getValue(word.last()))
    }
    private fun await(label: String, timeoutMs: Long = 20_000, condition: () -> Boolean): Long {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            var passed = false
            onMain { passed = condition() }
            if (passed) return SystemClock.elapsedRealtime() - start
            SystemClock.sleep(25)
        }
        var details = ""
        onMain { details = "text=${text()}; slots=${slots()}; pending=${pendingSwipes()}; status=${com.yboard.keyboard.local.LocalQwen.status.value}" }
        error("Timed out: $label; $details")
    }
    private fun launch(value: String, inputType: Int = 131073, options: Int = 0): Boolean {
        val encoded = java.util.Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
        val command = "am start -W -n com.yboard.keyboard.probe/com.yboard.keyboard.test.EditorProbeActivity -f 0x10008000 --es text64 '$encoded' --ei inputType $inputType --ei imeOptions $options"
        instrumentation.uiAutomation.executeShellCommand(command).use { fd -> java.io.FileInputStream(fd.fileDescriptor).use { it.readBytes() } }
        SystemClock.sleep(1000)
        var found = false
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (!found && SystemClock.elapsedRealtime() < deadline) {
            onMain {
                val type = Class.forName("android.app.ActivityThread")
                val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
                val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
                services.values.filterIsInstance<YboardIME>().firstOrNull { it.isInputViewShown && it.currentInputConnection != null }
                    ?.let { ime = it; found = true }
            }
            if (!found) SystemClock.sleep(100)
        }
        // OnePlus routes password fields to its protected system keyboard.
        if (!found && inputType == 129) return false
        check(found) { "IME service was not started by the probe editor" }
        await("synthetic editor connection") { text() == value }
        return true
    }

    fun checkComposerToolbar(): String {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
        Prefs.init(instrumentation.targetContext)
        val saved = Prefs.current
        try {
            onMain { Prefs.update { it.copy(language = "en", english = true, suggestions = true, autoCaps = false,
                toolbar = true, toolbarShortcuts = ToolbarShortcuts(), autofillChips = true) } }
            val multiline = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            launch("", multiline or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            onMain {
                val toolbar = root().toolbar
                check(toolbar.visibility == View.VISIBLE && !toolbar.showingSuggestions)
                check(ime.onCreateInlineSuggestionsRequest(Bundle()) == null) { "Multiline composer requested inline autofill" }
                val tools = root().settings.toolbarShortcuts.visible
                val mic = tools.indexOf(ToolbarShortcut.MIC)
                check(mic >= 0)
                val listener = toolbar.listener
                var tapped: ToolbarShortcut? = null
                toolbar.listener = object : ToolbarView.Listener {
                    override fun onToolbar(action: ToolbarShortcut) { tapped = action }
                }
                try {
                    tapToolbar(toolbar.width * (mic + 0.5f) / tools.size)
                    check(tapped == ToolbarShortcut.MIC) { "Microphone tap did not reach the shortcut" }
                } finally { toolbar.listener = listener }
            }
            val word = "coompleti"
            onMain { word.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) } }
            await("typing suggestions for the draft") {
                text() == word && "completion" in slots() && root().toolbar.showingSuggestions
            }
            onMain {
                val toolbar = root().toolbar
                tapToolbar(24f * toolbar.resources.displayMetrics.density)
                check(!toolbar.showingSuggestions && draft() == word) { "Grid tap did not reveal shortcuts" }
                "on".forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }
            }
            await("shortcuts stay visible after typing") { draft() == word + "on" && !root().toolbar.showingSuggestions }
            onMain {
                val toolbar = root().toolbar
                val tools = root().settings.toolbarShortcuts.visible
                val switchWidth = 48f * toolbar.resources.displayMetrics.density
                tapToolbar(switchWidth + (toolbar.width - switchWidth) * (tools.indexOf(ToolbarShortcut.EDIT) + 0.5f) / tools.size)
                check(toolbar.active == ToolbarShortcut.EDIT) { "Text editing shortcut did not open" }
                tapToolbar(switchWidth / 2f)
                check(toolbar.active == null && toolbar.showingSuggestions && draft() == word + "on") {
                    "Chevron tap did not return to suggestions for the current draft"
                }
                check(toolbar.performAccessibilityAction(R.id.action_switch_toolbar, null) && !toolbar.showingSuggestions)
            }

            launch("", multiline or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            onMain {
                check(!root().toolbar.showingSuggestions)
                word.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }
            }
            await("suggestions return in a new editor") { draft() == word && root().toolbar.showingSuggestions }
            onMain { repeat(word.length) { ime.onKey(KeyDef(KeyType.BACKSPACE)) } }
            await("toolbar after deleting the draft") { text().isEmpty() && !root().toolbar.showingSuggestions }
            onMain { VoiceRegression.checkComposer(instrumentation.targetContext, ime.currentInputConnection) }

            val recording = (instrumentation.targetContext.applicationContext as YboardApp).pendingVoiceRecording
            check(!recording.isPending) { "The test device already has a pending recording" }
            try {
                recording.save(Wav.encode(ByteArray(4_800), OpenAi.SAMPLE_RATE))
                launch("", multiline or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
                onMain {
                    check(root().toolbar.createAccessibilityNodeInfo().actionList.any {
                        it.id == R.id.action_voice_input && it.label == "Retry recording"
                    }) { "A new editor did not show Retry for saved audio" }
                }
            } finally {
                recording.remove()
            }

            launch("", InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND)
            onMain {
                check(ime.onCreateInlineSuggestionsRequest(Bundle()) == null) { "Single-line message composer requested inline autofill" }
                check(root().toolbar.createAccessibilityNodeInfo().actionList.any {
                    it.id == R.id.action_voice_input && it.label == "Start voice recording"
                }) { "The microphone did not return after the recording was cleared" }
            }
            launch("", InputType.TYPE_CLASS_NUMBER)
            onMain {
                check(ime.onCreateInlineSuggestionsRequest(Bundle()) != null) { "Numeric code field lost inline autofill" }
            }
            if (launch("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)) {
                onMain {
                    check(ime.onCreateInlineSuggestionsRequest(Bundle()) != null) { "Password field lost inline autofill" }
                }
            }
            return "Composer shortcuts, voice edits, saved recording retry, and password/code autofill passed"
        } finally { onMain { Prefs.update { saved } } }
    }

    fun checkEmailLanguage(): String {
        Prefs.init(instrumentation.targetContext)
        val saved = Prefs.current
        val emailBox = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        fun key(matches: (KeyDef) -> Boolean) = keyboard().layoutDef.rows.flatMap { it.keys }.single(matches)
        fun globe() = ime.onKey(key { it.type == KeyType.GLOBE })
        fun shows(language: String, whenever: String) {
            val shown = keyboard().layoutDef.language
            check(shown == language) { "$whenever: the letters are $shown instead of $language" }
        }
        try {
            // Hebrew is already the keyboard's language, so the switch in the email box doesn't change a setting.
            onMain { Prefs.update { it.copy(language = "he", english = true, hebrew = true, emailHelpers = true, autoCaps = false) } }
            launch("", emailBox)
            onMain {
                shows("en", "Email box")
                globe()
                shows("he", "Email box after 🌐")
                "יוסי".forEach { letter -> ime.onKey(key { it.label == letter.toString() }) }
            }
            await("Hebrew name without endings like @gmail.com") { text() == "יוסי" && slots().all { it.isEmpty() } }
            onMain {
                ime.onStartInputView(ime.currentInputEditorInfo, true) // Mail apps do this after you pick a contact.
                shows("he", "Email box after the app restarted the input")
                globe()
                shows("en", "Email box after a second 🌐")
                check(Prefs.current.activeLanguage == "en") { "🌐 in an email box didn't change the keyboard's language" }
                ime.onKey(key { it.type == KeyType.SYMBOLS })
                globe()
                shows("he", "Email box after 🌐 on the ?123 page")
                check(keyboard().layoutDef.letters)
            }
            launch("", emailBox)
            onMain { shows("he", "Next email box of the app") }
            launch("")
            onMain { shows("he", "Text box after choosing Hebrew") }
            launch("yossi", emailBox)
            onMain {
                shows("en", "Email box after a text box")
                check("@gmail.com" in slots()) { "No endings for an address: ${slots()}" }
                Prefs.update { it.copy(english = false) }
                globe()
                shows("he", "Email box with only Hebrew turned on, after 🌐")
                Prefs.update { it.copy(english = true, hebrew = false) }
                shows("en", "Email box after turning Hebrew off")
                check(keyboard().layoutDef.rows.last().keys.none { it.type == KeyType.GLOBE }) { "🌐 with one language" }
            }
            return "🌐 in email boxes, Hebrew names without endings, and English again in the next one passed"
        } finally { onMain { Prefs.update { saved } } }
    }

    /** Needs the downloaded model. Real touches on the letters, a made-up word as your own. */
    fun checkEmailSwipes(): String {
        val context = instrumentation.targetContext
        Prefs.init(context)
        val saved = Prefs.current
        val own = UserWords.get(context, "en")
        val word = "zorvikan"
        val app = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val page = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        val report = JSONObject()
        fun swipe(word: String, expected: String) {
            await("word list for $word") { keyboard().gestureTyping }
            onMain { touchGlide(word) }
            await("$expected after swiping $word") { draft() == expected && pendingSwipes() == 0 }
        }
        fun type(value: String) = onMain { value.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) } }
        try {
            onMain {
                FingerMap.clearAll(context)
                own.forget(word)
                own.record(word, 2, null)
                // Hebrew is the keyboard's language: the box still reads English swipes.
                Prefs.update { it.copy(language = "he", english = true, hebrew = true, emailHelpers = true, suggestions = true,
                    swipeTyping = true, learnWords = true, autoCaps = false) }
            }
            launch("", app)
            swipe("dana", "dana")
            await("other words around the ending") { slots().getOrNull(1) == "@gmail.com" && slots()[0].isNotEmpty() }
            check(slots().all { it == it.lowercase() && !it.endsWith("'s") }) { "Not as in an address: ${slots()}" }
            val other = slots()[0]
            report.put("dana", JSONArray(slots()))
            onMain { ime.onSuggestion(0) }
            await("another word in the same place, without a space") { draft() == other && "dana" in slots() }
            onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)) }
            await("backspace takes the whole word") { draft().isEmpty() }
            swipe("dana", "dana")
            onMain { ime.onSuggestion(1) }
            await("ending after a swipe") { draft() == "dana@gmail.com" }

            launch("", app)
            swipe("dana", "dana")
            swipe("levi", "dana levi")
            type("a")
            await("a letter after a name starts the next one") { draft() == "dana levi a" }
            launch("dana@example.com,", app)
            swipe("levi", "dana@example.com, levi")
            type(".")
            swipe("dana", "dana@example.com, levi.dana")
            type("7")
            await("a digit stays with the address") { draft() == "dana@example.com, levi.dana7" }
            onMain { ime.currentInputConnection.setSelection(0, draft().length) }
            await("everything selected") { ime.currentInputConnection.getSelectedText(0)?.toString() == "dana@example.com, levi.dana7" }
            swipe("levi", "levi")
            launch("", app)
            onMain { ime.onKey(KeyDef(KeyType.SHIFT)) }
            swipe("dana", "Dana")

            launch("", page)
            swipe("dana", "dana")
            swipe("levi", "danalevi")
            type("a")
            await("one address on a web page") { draft() == "danalevia" }

            launch("", app)
            swipe(word, word)
            onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("space after the own word") { draft() == "$word " }
            onMain {
                check(own.count(word) == 2) { "Learned a word in an email box" }
                check(context.getSharedPreferences("yboard_finger", Context.MODE_PRIVATE).all.isEmpty()) { "Learned a swipe in an email box" }
            }
            launch("", app, options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            onMain { touchGlide(word) }
            await("private box finished") { pendingSwipes() == 0 }
            onMain { check(word !in draft()) { "Used an own word in a private box" } }

            launch("", app)
            onMain { ime.onKey(keyboard().layoutDef.rows.last().keys.single { it.type == KeyType.GLOBE }) }
            swipe("דנה", "דנה")
            await("other Hebrew words around the name") { slots().getOrNull(1) == "דנה" && slots()[0].isNotEmpty() }
            report.put("דנה", JSONArray(slots()))
            swipe("לוי", "דנה לוי")
            onMain { Prefs.update { it.copy(suggestions = false) } }
            await("no other words with suggestions off") { slots().all { it.isEmpty() } }
            onMain { Prefs.update { it.copy(suggestions = true, swipeTyping = false) }; check(!keyboard().gestureTyping) }
            return report.put("passed", "English and Hebrew names, spaces, addresses, another word, endings, own words used and not learned").toString()
        } finally {
            onMain {
                own.forget(word)
                FingerMap.clearAll(context)
                Prefs.update { saved }
            }
        }
    }

    /** The emoji for a word in the strip, the emoji screen, holding an emoji for its versions, and the search. */
    fun checkEmoji(): String {
        val context = instrumentation.targetContext
        Prefs.init(context)
        val saved = Prefs.current
        val savedRecent = Prefs.recentEmoji()
        fun type(text: String) = text.forEach { ime.onKey(KeyDef(if (it == ' ') KeyType.SPACE else KeyType.CHAR, it.toString())) }
        fun tapEmoji() = tapToolbar(suggestionCenters(root().toolbar).getValue(slots().lastIndex))
        fun offers(emoji: String) = slots().lastOrNull() == emoji
        fun panel() = root().panelView as? EmojiPanel
        fun views(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
        }
        fun center(view: View) = IntArray(2).also(view::getLocationOnScreen).let { Pt(it[0] + view.width / 2f, it[1] + view.height / 2f) }
        fun shown(text: String, inside: View) =
            views(inside).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == text }
        fun inList(text: String) = shown(text, views(root()).filterIsInstance<ListView>().single())
        fun described(text: String) = views(root()).single { it.isShown && it.contentDescription == text }
        fun choices(owner: View): View? {
            val touch = owner.javaClass.getDeclaredField("touch").apply { isAccessible = true }.get(owner)!!
            return touch.javaClass.getDeclaredField("choices").apply { isAccessible = true }.get(touch) as View?
        }
        /** A real finger on the screen: down on the first point, held there, and up on the last one. */
        fun touch(vararg points: Pt, holdMs: Long = 0) {
            val started = SystemClock.uptimeMillis()
            fun send(action: Int, point: Pt) {
                val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
            send(MotionEvent.ACTION_DOWN, points.first())
            SystemClock.sleep(holdMs)
            points.drop(1).forEach { send(MotionEvent.ACTION_MOVE, it) }
            send(MotionEvent.ACTION_UP, points.last())
        }
        fun find(what: () -> View?): Pt {
            var point: Pt? = null
            await("a view to touch") { what()?.takeIf { it.width > 0 }?.let { point = center(it) }; point != null }
            return point!!
        }
        val hold = ViewConfiguration.getLongPressTimeout() + 250L
        try {
            onMain {
                Prefs.saveRecentEmoji(emptyList())
                Prefs.update { it.copy(language = "en", english = true, hebrew = true, suggestions = true, nextWords = true, emojiSuggest = true,
                    emojiLook = EmojiLook(), learnWords = false, autoCaps = false, toolbar = true, toolbarShortcuts = ToolbarShortcuts()) }
            }
            launch("")
            val loading = await("the list of emoji") { EmojiSearch.isLoaded }
            onMain { type("pizza") }
            await("🍕 in place of the third word") { slots().size == 3 && offers("🍕") }
            onMain { tapEmoji() }
            await("the word stays") { text() == "pizza 🍕 " && !offers("🍕") }
            onMain { type("coffee ") }
            await("☕ after a space") { offers("☕") }
            onMain { tapEmoji() }
            await("no second space") { text() == "pizza 🍕 coffee ☕ " }
            onMain { touchGlide("pizza") }
            await("🍕 next to a swiped word") { text().endsWith("☕ pizza") && slots().size == 4 && offers("🍕") }
            onMain { tapEmoji() }
            await("the swiped word stays") { text().endsWith("☕ pizza 🍕 ") }
            onMain { type("!") }
            await("a mark right after the emoji") { text().endsWith("pizza 🍕!") }
            onMain {
                check(Prefs.recentEmoji() == listOf("🍕", "☕")) { "Recent: ${Prefs.recentEmoji()}" }
                Prefs.update { it.copy(emojiSuggest = false) }
                type(" pizza")
            }
            await("no emoji after switching them off") { text().endsWith("🍕! pizza") && slots().size == 3 && slots()[1].isNotEmpty() && !offers("🍕") }
            onMain { Prefs.update { it.copy(emojiSuggest = true, language = "he", emojiLook = EmojiLook(3)) } }
            launch("מזל טוב")
            await("🎉 for two Hebrew words") { offers("🎉") }
            launch("תודה")
            await("a hand in the chosen skin tone") { offers("🙏🏽") }
            onMain { Prefs.update { it.copy(language = "en", emojiLook = EmojiLook()) } }
            for (private in listOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI)) {
                launch("pizza", InputType.TYPE_CLASS_TEXT or private)
                onMain { check("🍕" !in slots()) { "An emoji in an address" } }
            }

            launch("")
            var height = 0
            onMain {
                height = root().height
                ime.onLongPress(KeyDef(KeyType.COMMA, ","))
            }
            val opening = await("the emoji screen in place of the toolbar") {
                panel()?.isLaidOut == true && !root().toolbar.isShown && inList("😀") != null
            }
            onMain { check(root().height == height) { "The keyboard's height changed from $height to ${root().height}" } }
            touch(find { inList("🍕") })
            await("a recent emoji") { text() == "🍕" }
            touch(find { described("People") })
            val wave = find { inList("👋") }
            touch(wave, holdMs = hold)
            await("the versions stay open") { choices(panel()!!)?.isLaidOut == true && text() == "🍕" }
            touch(find { described("Space") })
            await("a tap next to the versions only closes them") { choices(panel()!!) == null && text() == "🍕" }
            touch(wave, holdMs = hold)
            touch(find { shown("👋🏿", choices(panel()!!)!!) })
            await("a tap on a version") { text() == "🍕👋🏿" && choices(panel()!!) == null }
            await("the other hands follow") { inList("👌🏿") != null && Prefs.current.emojiLook == EmojiLook(5) }
            // Down on the hand, over to another version without letting go.
            val apart = root().resources.displayMetrics.density * 44
            touch(wave, holdMs = hold)
            val lighter = find { shown("👋🏽", choices(panel()!!)!!) }
            touch(find { described("Space") })
            await("closed") { choices(panel()!!) == null }
            touch(wave, Pt(lighter.x + apart, lighter.y), lighter, holdMs = hold)
            await("sliding to a version") { text() == "🍕👋🏿👋🏽" && choices(panel()!!) == null && inList("👌🏽") != null }
            touch(find { described("Recently used") })
            await("the last ones first") { inList("👋🏽") != null && inList("👋🏿") != null && inList("🍕") != null }
            touch(find { described("Delete") })
            await("one whole emoji deleted") { text() == "🍕👋🏿" }

            touch(find { described("Search emoji") })
            await("recent emoji before typing") { root().searchBar?.let { bar -> shown("👋🏽", bar) != null && shown("🍕", bar) != null } == true }
            onMain { ime.onKey(KeyDef(KeyType.ENTER)); type("love") }
            await("❤️ first for love") { root().searchBar?.let { shown("❤️", it) } != null && text() == "🍕👋🏿" }
            onMain { ime.onKey(KeyDef(KeyType.ENTER)) }
            await("Enter takes the first one") { text() == "🍕👋🏿❤️" }
            onMain { repeat(4) { ime.onKey(KeyDef(KeyType.BACKSPACE)) }; type("clap") }
            touch(find { root().searchBar?.let { shown("👏🏽", it) } }, holdMs = hold)
            touch(find { choices(root().searchBar!!)?.let { shown("👏", it) } })
            await("a version from the search") { text() == "🍕👋🏿❤️👏" && Prefs.current.emojiLook == EmojiLook() }
            onMain { check(Prefs.recentEmoji().take(3) == listOf("👏", "❤️", "👋🏽")) { "Recent: ${Prefs.recentEmoji()}" } }
            return "List of emoji after another $loading ms, screen after $opening ms. Emoji for typed, finished and swiped words, two words, Hebrew, the switch, address boxes, the emoji screen, versions by tap and slide, recent ones and the search passed"
        } finally {
            onMain { Prefs.saveRecentEmoji(savedRecent); Prefs.update { saved } }
        }
    }

    fun checkAdaptivePredictions(): String {
        val context = instrumentation.targetContext
        Prefs.init(context)
        QwenModel.init(context)
        val saved = Prefs.current
        val sentenceInput = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        try {
            onMain {
                val toolbar = ToolbarView(context)
                var tapped = -1
                toolbar.listener = object : ToolbarView.Listener {
                    override fun onToolbar(action: ToolbarShortcut) = Unit
                    override fun onSuggestion(index: Int) { tapped = index }
                }
                fun layout(widthDp: Int) {
                    val width = (toolbar.resources.displayMetrics.density * widthDp).roundToInt()
                    toolbar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), 0)
                    toolbar.layout(0, 0, width, toolbar.measuredHeight)
                }
                val candidates = listOf("go", "yes", "do", "extraordinarilylongsuggestion", "collaboration", "reconsidering", ",")
                toolbar.setSuggestions(candidates, 1, fitToWidth = true)
                layout(412)
                val wide = suggestionCenters(toolbar)
                check(wide.keys == setOf(0, 1, 2, 6)) { "Expected three words and a mark, got ${wide.keys}" }
                wide.forEach { (index, x) ->
                    tapToolbar(x, toolbar)
                    check(tapped == index) { "Tap selected $tapped instead of $index" }
                }
                layout(318)
                check(suggestionCenters(toolbar).keys == setOf(0, 1, 6))
                toolbar.setSuggestions(listOf("go", "yes", "do", "one", "two", "be"), 1, fitToWidth = true)
                layout(412)
                check(suggestionCenters(toolbar).size > 3)
                check(QwenModel.selectedState.ready)
                Prefs.update { it.copy(language = "en", suggestions = true, nextWords = true, toolbar = true,
                    toolbarShortcuts = ToolbarShortcuts(), learnWords = false, autoCaps = true) }
            }

            launch("On the other hand", sentenceInput)
            onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("comma after typing a space") { "," in slots() }
            onMain { tapToolbar(suggestionCenters(root().toolbar).getValue(slots().indexOf(","))) }
            await("comma attached to the finished word") { text() == "On the other hand, " }

            launch("Thanks for your hel", sentenceInput)
            await("help completion") { "help" in slots() }
            onMain { tapToolbar(suggestionCenters(root().toolbar).getValue(slots().indexOf("help"))) }
            await("period after accepting a word") { "." in slots() && text() == "Thanks for your help " }
            onMain { tapToolbar(suggestionCenters(root().toolbar).getValue(slots().indexOf("."))) }
            await("period attached to the completed word") { text() == "Thanks for your help. " }
            onMain { ime.onKey(KeyDef(KeyType.CHAR, "t")) }
            await("sentence capitalization") { text() == "Thanks for your help. T" }

            launch("On the other hand ", sentenceInput)
            await("comma before moving the cursor") { "," in slots() }
            onMain {
                val index = slots().indexOf(",")
                ime.currentInputConnection.setSelection(3, 3)
                ime.onSuggestion(index)
                check(draft() == "On the other hand ") { "A stale punctuation tap changed the draft" }
            }
            return "Width-based fit, full tap targets, adaptive word count, comma, period, capitalization, and stale cursor guard passed"
        } finally {
            onMain { Prefs.update { saved } }
        }
    }

    /** Measures the real IME from synthetic finger lift until the editor receives the word. */
    fun glideBenchmark(): String {
        Prefs.init(instrumentation.targetContext)
        val saved = Prefs.current
        val report = JSONArray()
        val fixtures = listOf(
            Triple("en", "I will be ", "there"),
            Triple("en", "We talked about the plans for the week and ".repeat(10) + "I will be ", "there"),
            Triple("he", "אני רוצה לשתות ", "מים"),
        )
        try {
            for ((language, prefix, word) in fixtures) {
                // Isolate glide preparation from background next-word requests.
                onMain { Prefs.update { it.copy(language = language, english = true, hebrew = true, suggestions = true, nextWords = false,
                    learnWords = false, autoCaps = false, swipeTyping = true) } }
                var expectedStrip: List<String>? = null
                val times = mutableListOf<Double>()
                repeat(6) { trial ->
                    launch(prefix)
                    await("glide keyboard ready") { keyboard().gestureTyping && keyboard().width > 0 }
                    var lifted = 0L
                    onMain {
                        touchGlide(word) {
                            // Simulate the worker time available during a short gesture.
                            SystemClock.sleep(200)
                            lifted = SystemClock.elapsedRealtimeNanos()
                        }
                    }
                    await("glide benchmark $language $trial") { draft() == prefix + word && slots().getOrNull(1) == word }
                    times += (SystemClock.elapsedRealtimeNanos() - lifted) / 1_000_000.0
                    onMain {
                        if (expectedStrip == null) expectedStrip = slots().toList()
                        check(expectedStrip == slots()) { "Replay produced different alternatives" }
                    }
                }
                report.put(JSONObject().put("language", language).put("contextLength", prefix.length)
                    .put("ms", JSONArray(times.drop(1))).put("strip", JSONArray(expectedStrip)))
            }
        } finally { onMain { Prefs.update { saved } } }
        return JSONObject().put("model", QwenModel.selected.label).put("glides", report).toString()
    }

    fun run(): String {
        Prefs.init(instrumentation.targetContext)
        val saved = Prefs.current
        val report = JSONObject()
        try {
            onMain { Prefs.update { it.copy(language = "en", suggestions = true, nextWords = true,
                learnWords = false, autoCorrect = true, autoCaps = false, swipeTyping = true) } }
            launch("See you to")
            onMain { ime.onKey(KeyDef(KeyType.CHAR, "m")) }
            report.put("completionWaitMs", await("prefix completion") { slots().contains("tomorrow") })
            onMain {
                check(slots().filter { it.isNotEmpty() }.all { it.startsWith("tom", true) })
                ime.onSuggestion(slots().indexOf("tomorrow"))
            }
            await("accepted completion") { text() == "See you tomorrow " }
            report.put("nextWordWaitMs", await("next word") { slots().any { it.isNotEmpty() } })
            onMain { ime.onSuggestion(slots().indexOfFirst { it.isNotEmpty() }) }
            await("second suggestion tap") { text().length > "See you tomorrow ".length }
            onMain {
                val expected = text().dropLast(1) + "."
                ime.onKey(KeyDef(KeyType.PERIOD, "."))
                check(text() == expected)
            }
            launch("See you tom")
            await("prefix completion for comma") { slots().contains("tomorrow") }
            onMain {
                ime.onSuggestion(slots().indexOf("tomorrow"))
                ime.onKey(KeyDef(KeyType.COMMA, ","))
                check(text() == "See you tomorrow,")
            }
            launch("See you tom")
            await("prefix completion before cursor move") { slots().contains("tomorrow") }
            onMain { ime.onSuggestion(slots().indexOf("tomorrow")) }
            await("accepted completion before cursor move") { text() == "See you tomorrow " }
            onMain {
                ime.currentInputConnection.setSelection(4, 4)
                ime.onKey(KeyDef(KeyType.COMMA, ","))
                check(text() == "See ,")
                check(ime.currentInputConnection.getTextAfterCursor(80, 0).toString() == "you tomorrow ")
            }
            launch("teh")
            onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("literal typing") { text() == "teh " }
            fun modelText() = (YboardIME::class.java.getDeclaredMethod("localInput").apply { isAccessible = true }.invoke(ime) as SentenceContext.Input).context
            val message = "The tickets are here! " + "I remember the conversation about our plans. ".repeat(20)
            launch(message + "See you tom")
            onMain { check(modelText() == message + "See you ") { "The message was cut" } }
            await("prefix completion in a long message") { slots().contains("tomorrow") }
            launch(message.repeat(9) + "See you tom")
            onMain { check(modelText().length in 700..2000 && modelText().endsWith("our plans. See you ")) { "Unexpected part: ${modelText().length}" } }
            await("prefix completion after more than 8,000 characters") { slots().contains("tomorrow") }
            launch("I will be ")
            val centers = "qwertyuiop".mapIndexed { i, c -> c to Pt(i * 100f, 0f) }.toMap() +
                "asdfghjkl".mapIndexed { i, c -> c to Pt((i + .5f) * 100, 140f) }.toMap() +
                "zxcvbnm".mapIndexed { i, c -> c to Pt((i + 1.5f) * 100, 280f) }.toMap()
            fun glide(word: String) {
                ime.onSwipeStart()
                ime.onSwipe(word.map { centers.getValue(it) }, centers, 100f)
            }
            onMain { glide("there") }
            report.put("swipeWaitMs", await("contextual swipe") {
                text() == "I will be there" && slots().contains("there") && field("stripCursor").getInt(ime) == text().length
            })
            onMain { ime.onSuggestion(slots().indexOf("there")) }
            await("accepted swipe") { text() == "I will be there " }
            onMain {
                ime.onKey(KeyDef(KeyType.PERIOD, "."))
                check(text() == "I will be there.")
            }
            launch("I want ")
            onMain {
                val u = centers.getValue('u')
                val path = "you".map { centers.getValue(it) } + Pt(u.x - 135f, u.y)
                ime.onSwipeStart()
                ime.onSwipe(path, centers, 100f)
            }
            await("glide ending between keys") { text() == "I want you" && slots().contains("you") }
            launch("I will be ")
            onMain {
                touchGlide("there")
                touchGlide("again")
                touchGlide("tomorrow")
                check(pendingSwipes() == 3) { "All three released gestures should be queued" }
                check(text() == "I will be ")
            }
            report.put("queuedSwipeWaitMs", await("three swipes in order", timeoutMs = 60_000) {
                text() == "I will be there again tomorrow"
            })
            onMain { check(slots().contains("tomorrow")) }
            launch("Move the cursor ")
            onMain {
                glide("there")
                glide("again")
                check(pendingSwipes() == 2)
                ime.currentInputConnection.setSelection(4, 4)
            }
            await("swipes discarded after cursor move") { pendingSwipes() == 0 }
            onMain { check(text() == "Move" && ime.currentInputConnection.getTextAfterCursor(80, 0).toString() == " the cursor ") }
            launch("A new message ")
            onMain {
                ime.onSwipe("there".map { centers.getValue(it) }, centers, 100f)
                ime.onKey(KeyDef(KeyType.CHAR, "x"))
            }
            SystemClock.sleep(1000)
            onMain { check(text() == "A new message x") }
            checkMixedTyping()
            checkAddressBarGlide()
            launch("Private ", options = 0x1000000)
            onMain {
                val allowed = YboardIME::class.java.getDeclaredMethod("localAllowed").apply { isAccessible = true }.invoke(ime) as Boolean
                check(!allowed && slots().isEmpty())
            }
            val ownPassword = launch("secret", inputType = 129)
            onMain {
                if (ownPassword) { check(slots().isEmpty()); check(!(field("learningAllowed").get(ime) as Boolean)) }
                else check(!com.yboard.keyboard.text.EditorPolicy.suggestions(129))
            }
            if (!ownPassword) {
                val dump = instrumentation.uiAutomation.executeShellCommand("dumpsys input_method").use { fd ->
                    java.io.FileInputStream(fd.fileDescriptor).use { it.readBytes().toString(Charsets.UTF_8) }
                }
                val current = Regex("mCurId=(\\S+)").find(dump)?.groupValues?.get(1).orEmpty()
                check(current.isNotEmpty() && !current.startsWith("com.yboard.keyboard/")) { "No replacement password keyboard was active" }
            }
            report.put("passwordKeyboard", if (ownPassword) "Yboard guarded" else "OnePlus protected keyboard")
            checkWordReplacement()
            checkReportedPredictions()
            checkPersonalWords()
            checkPersonalSwipes()
            launch("Finished ")
            report.put("passed", "prefix completion, consecutive taps, punctuation after suggestions, literal spaces at a moved cursor, whole message, last part of a long text, model-ranked swipes, ordered glide queue, cursor and tap cancellation, spacing after completed glides, standalone I, address bar glide, private/password guards, clipped where glide, word-end glide alternatives, edge completion capitalization, next words after a space, learned words that are offered, saved, switched off and forgotten, a word typed once that can be swiped, and a finger map that learns only from kept swipes")
            return report.toString()
        } finally { onMain { Prefs.update { saved } } }
    }

    fun checkSpellingSuggestions(): String {
        Prefs.init(instrumentation.targetContext)
        val saved = Prefs.current
        val report = JSONObject()
        val prefix = "I tried "
        val typo = "coompletion"
        val expected = "completion"
        fun typeLetters(before: String, value: String) {
            value.forEachIndexed { index, letter ->
                onMain { ime.onKey(KeyDef(KeyType.CHAR, letter.toString())) }
                await("typed ${value.take(index + 1)}") { text() == before + value.take(index + 1) }
            }
        }
        try {
            onMain { Prefs.update { it.copy(language = "en", english = true, hebrew = true,
                suggestions = true, nextWords = false, autoCaps = false, learnWords = false) } }
            val completionContext = "Let’s add another "
            launch(completionContext)
            typeLetters(completionContext, "animatio")
            await("completion for animatio") { "animation" in slots() }
            onMain { ime.onSuggestion(slots().indexOf("animation")) }
            await("accepted dictionary completion") { draft() == "${completionContext}animation " }

            launch(prefix)
            report.put("modelReady", QwenModel.selectedState.ready)
            typeLetters(prefix, "coompleti")
            await("correction for unfinished typo") { expected in slots() }
            onMain { report.put("partialStrip", JSONArray(slots())) }
            typeLetters(prefix + "coompleti", "on")
            await("correction for complete typo") { text() == prefix + typo && slots().getOrNull(1) == expected }
            onMain {
                report.put("fullStrip", JSONArray(slots()))
                ime.onSuggestion(slots().indexOf(expected))
            }
            await("accepted typing correction") { draft() == "$prefix$expected " }

            launch(prefix + typo)
            onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("space preserves typed spelling") { draft() == "$prefix$typo " }

            val sentence = "$prefix$typo, then carried on."
            launch(sentence)
            val wordEnd = prefix.length + typo.length
            onMain { ime.currentInputConnection.setSelection(wordEnd, wordEnd) }
            await("correction at earlier word end") { field("replacement").get(ime) != null && expected in slots() }
            val inside = prefix.length + 4
            onMain { ime.currentInputConnection.setSelection(inside, inside) }
            await("correction inside earlier word") { text() == sentence.take(inside) && expected in slots() }
            onMain { ime.onSuggestion(slots().indexOf(expected)) }
            await("correction preserves surrounding draft") { draft() == sentence.replace(typo, expected) }

            checkComposeWordReplacement()

            onMain { Prefs.update { it.copy(language = "he") } }
            launch("שלומ")
            await("Hebrew correction") { "שלום" in slots() }
            onMain { ime.onSuggestion(slots().indexOf("שלום")) }
            await("accepted Hebrew correction") { draft() == "שלום " }

            launch("שלומ", options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            onMain { check(slots().isEmpty()) }
            report.put("passed", "prefix completion, typing, earlier word end and inside, preserved punctuation, Compose replacement, Hebrew and private editor")
            return report.toString()
        } finally { onMain { Prefs.update { saved } } }
    }

    private fun checkComposeWordReplacement() {
        Setup.close(instrumentation.targetContext) // The test field is on the home screen.
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        try {
            val automation = instrumentation.uiAutomation
            automation.waitForIdle(250, 5_000)
            fun findPrompt(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                if (node.text?.toString() == "Tap here to try Yboard…") return node
                return (0 until node.childCount).firstNotNullOfOrNull { node.getChild(it)?.let(::findPrompt) }
            }
            val prompt = automation.rootInActiveWindow?.let(::findPrompt)
                ?: error("Could not find Yboard's Compose test field")
            val bounds = Rect().apply { prompt.getBoundsInScreen(this) }
            val downTime = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                    bounds.exactCenterX(), bounds.exactCenterY(), 0)
                try { instrumentation.sendPointerSync(event) } finally { event.recycle() }
            }
            await("Compose editor connected") {
                ime.currentInputEditorInfo?.packageName == instrumentation.targetContext.packageName && ime.isInputViewShown
            }

            val sentence = "I saw 'teh', then left."
            onMain { ime.onText(sentence) }
            await("typed in Compose") { text() == sentence }
            val caret = sentence.indexOf("teh") + 1
            onMain { ime.currentInputConnection.setSelection(caret, caret) }
            await("Compose correction offered") { text() == sentence.take(caret) && "the" in slots() }
            onMain { ime.onSuggestion(slots().indexOf("the")) }
            await("Compose word replaced and caret after correction", timeoutMs = 5_000) {
                text() == "I saw 'the" && draft() == "I saw 'the', then left."
            }
        } finally { onMain { activity.finish() } }
    }

    /** A made-up word is offered from its second use, also after the word it followed, until it is forgotten. */
    private fun checkPersonalWords() {
        val context = instrumentation.targetContext
        val user = UserWords.get(context, "en")
        val word = "zorvikan"
        val prefs = Prefs.current
        fun saved(file: String) = context.getSharedPreferences(file, Context.MODE_PRIVATE).getString("en", "").orEmpty()
        fun type(value: String) = value.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }
        fun modelAnswered() = field("qwenInput").get(ime) != null
        onMain {
            user.forget(word)
            Prefs.update { it.copy(learnWords = true) }
        }
        try {
            repeat(2) { use ->
                launch("I will bring the zor")
                await("model answer before use ${use + 1}") { modelAnswered() }
                onMain { check(word !in slots()) { "Offered after $use uses: ${slots()}" } }
                launch("I will bring ")
                onMain { type(word); ime.onKey(KeyDef(KeyType.SPACE, " ")) }
                await("use ${use + 1} learned") { text() == "I will bring $word " && user.count(word) == use + 1 }
            }
            launch("I will bring the zor")
            await("learned word completes a prefix") { modelAnswered() && word in slots() }
            onMain { ime.onSuggestion(slots().indexOf(word)) }
            await("accepted learned word") { text() == "I will bring the $word " && user.count(word) == 4 }
            launch("I will bring ")
            await("learned word expected after the word it followed") { word in slots() }
            await("words and what follows them saved") {
                saved("yboard_words").contains(word) && Regex("\\bbring \\d+ (\\S+ \\d+ )*$word 2").containsMatchIn(saved("yboard_next"))
            }
            onMain { Prefs.update { it.copy(learnWords = false) } }
            launch("I will bring the zor")
            await("learning off hides learned words") { modelAnswered() && slots().any { it.isNotEmpty() } && word !in slots() }
            onMain {
                Prefs.update { it.copy(learnWords = true) }
                user.forget(word)
            }
            await("forgotten everywhere") { !saved("yboard_words").contains(word) && !saved("yboard_next").contains(word) }
        } finally {
            onMain {
                user.forget(word)
                Prefs.update { prefs }
            }
        }
    }

    /** A word typed once can be swiped, and only swipes you keep teach the finger map. */
    private fun checkPersonalSwipes() {
        val context = instrumentation.targetContext
        val user = UserWords.get(context, "en")
        val word = "zorvikan"
        val prefs = Prefs.current
        val maps = context.getSharedPreferences("yboard_finger", Context.MODE_PRIVATE)
        fun english() = maps.all.filterKeys { it.startsWith("en ") }
        fun swipe() {
            launch("I will bring ")
            onMain { touchGlide(word) }
            await("swipe finished") { pendingSwipes() == 0 }
        }
        onMain {
            user.forget(word)
            FingerMap.clearAll(context)
            Prefs.update { it.copy(learnWords = true) }
        }
        try {
            swipe()
            onMain { check(word !in text()) { "Swiped a word nobody typed before" } }
            launch("I will bring ")
            onMain { word.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }; ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("word typed once") { user.count(word) == 1 }
            swipe()
            await("a word typed once can be swiped") { text() == "I will bring $word" }
            onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)) }
            await("swiped word removed") { text() == "I will bring " }
            check(english().isEmpty()) { "Learned from a swipe that was removed: ${english()}" }
            swipe()
            await("swiped again") { text() == "I will bring $word" }
            onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
            await("kept swipe teaches the finger map") { english().keys == setOf("en OFF upright") && user.count(word) == 2 }
            val learned = english()
            onMain { Prefs.update { it.copy(learnWords = false) } }
            swipe()
            onMain {
                check(word !in text()) { "Used a learned word with learning off" }
                ime.onKey(KeyDef(KeyType.SPACE, " "))
            }
            check(english() == learned) { "Learned a swipe with learning off" }
        } finally {
            onMain {
                user.forget(word)
                FingerMap.clearAll(context)
                Prefs.update { prefs }
            }
        }
    }

    fun checkTypingDiagnostics(): String {
        val context = instrumentation.targetContext
        val log = File(context.noBackupFilesDir, "typing-diagnostics.jsonl")
        check(TypingDiagnostics.recording == null && !log.exists() &&
            !File(context.noBackupFilesDir, "typing-diagnostics-previous.jsonl").exists()) {
            "Use an emulator with recording off and no existing typing log"
        }
        val saved = Prefs.current
        fun type(value: String) = value.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }
        try {
            onMain {
                Prefs.update {
                    it.copy(language = "en", english = true, hebrew = true, suggestions = true, nextWords = true, learnWords = false,
                        autoCaps = false, swipeTyping = true)
                }
            }
            launch("Before opt-in ")
            onMain { type("offrecord") }
            await("typed before opt-in") { text() == "Before opt-in offrecord" }
            check(!log.exists())

            launch("See you to")
            onMain {
                TypingDiagnostics.setEnabled(true)
                type("m")
            }
            await("completion in diagnostic session", timeoutMs = 45_000) { slots().contains("tomorrow") }
            onMain { ime.onSuggestion(slots().indexOf("tomorrow")) }
            await("committed completion") { text() == "See you tomorrow " }
            await("next-word predictions", timeoutMs = 45_000) { slots().any { it.isNotEmpty() } }
            launch("I will be ")
            await("glide keyboard ready") { keyboard().gestureTyping }
            onMain { touchGlide("there") }
            await("recorded glide", timeoutMs = 45_000) { text() == "I will be there" && slots().contains("there") }
            onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)); type("early") }
            await("manual correction after glide") { text() == "I will be early" }

            onMain { Prefs.update { it.copy(language = "he", suggestions = false) } }
            launch("הקודמץ")
            onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)); type("ת") }
            await("Hebrew manual correction") { text() == "הקודמת" }

            if (launch("pwfixture", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)) {
                onMain { type("hiddenfixture") }
                await("typed in password editor") { text() == "pwfixturehiddenfixture" }
            }
            onMain { TypingDiagnostics.setEnabled(false) }
            launch("After opt-out ")
            onMain { type("offagain") }
            await("typed after opt-out") { text() == "After opt-out offagain" }
            await("diagnostic log persisted") { log.exists() && log.readText().contains("\"recording_stopped\"") }

            val raw = log.readText()
            val rows = raw.lineSequence().filter { it.isNotBlank() }.map(::JSONObject).toList()
            fun events(name: String) = rows.filter { it.getString("event") == name }
            check(events("suggestions_shown").any { it.optString("source") == "next_word" })
            check(events("prediction_result").any { (it.optJSONArray("candidates")?.length() ?: 0) > 0 })
            check(events("suggestion_tapped").any { it.optString("replacing") == "tom" && it.optString("word") == "tomorrow" })
            val path = events("glide_path").single()
            check(path.getJSONArray("path").length() > 2)
            val gesture = path.getInt("gestureId")
            val ranked = events("glide_ranked").single()
            check(ranked.getInt("gestureId") == gesture)
            check(ranked.getLong("scoringMs") > 0 && ranked.getLong("workerWaitMs") >= 0)
            check(events("glide_result").single().optString("word") == "there")
            val edits = events("editor_edit")
            check(edits.any { it.optInt("relatedId") == gesture && it.optString("source") == "glide" })
            check(edits.any { it.optJSONObject("change")?.optString("removed") == "there" })
            check(edits.any { it.optJSONObject("after")?.optString("beforeCursor") == "I will be early" })
            check(edits.any { it.optJSONObject("change")?.optString("removed") == "ץ" })
            check(edits.any { it.optJSONObject("after")?.optString("beforeCursor") == "הקודמת" })
            listOf("offrecord", "offagain", "pwfixture", "hiddenfixture").forEach { fixture ->
                check(fixture !in raw) { "Unexpected fixture in log: $fixture" }
            }
            return "Typing diagnostics captured glide ranking, completion, next words, and English and Hebrew corrections. Off and password fields stayed out of the log."
        } finally {
            onMain {
                TypingDiagnostics.setEnabled(false)
                Prefs.update { saved }
            }
            runBlocking { TypingDiagnostics.clear() }
        }
    }

    fun checkCorrectionLearning(): String {
        val context = instrumentation.targetContext
        Prefs.init(context)
        val saved = Prefs.current
        val hebrew = UserWords.get(context, "he")
        val english = UserWords.get(context, "en")
        val typo = "הקודמץ"
        val correct = "הקודמת"
        val typos = listOf(hebrew to typo, english to "teh")
        onMain { typos.forEach { (store, word) -> store.forget(word) } }
        val correctBefore = hebrew.count(correct)
        val theBefore = english.count("the")
        fun starts(store: UserWords, word: String) = store.next.after("")?.counts?.get(word) ?: 0
        val correctStarts = starts(hebrew, correct)
        fun type(word: String) = word.forEach { ime.onKey(KeyDef(KeyType.CHAR, it.toString())) }
        fun space() = ime.onKey(KeyDef(KeyType.SPACE, " "))
        fun backspace() = ime.onKey(KeyDef(KeyType.BACKSPACE))
        fun move(offset: Int) {
            onMain { check(ime.currentInputConnection.setSelection(offset, offset)) }
            await("caret reached $offset") { field("selEnd").getInt(ime) == offset && text().length == offset }
        }
        try {
            onMain { Prefs.update { it.copy(language = "he", learnWords = true, suggestions = false,
                autoCaps = false, doubleSpacePeriod = false) } }
            launch("")
            onMain { type(typo); space() }
            await("Hebrew typo initially counted") {
                draft() == "$typo " && hebrew.count(typo) == 1 && starts(hebrew, typo) == 1
            }
            val persisted = context.getSharedPreferences("yboard_words", Context.MODE_PRIVATE)
            fun storedHebrew() = JSONObject(persisted.getString("he", "{}").orEmpty())
            await("original typo saved") { storedHebrew().has(typo) }
            onMain { backspace(); backspace(); type("ת"); space() }
            await("final-letter correction transfers learning") {
                draft() == "$correct " && hebrew.count(correct) == correctBefore + 1 && hebrew.count(typo) == 0 &&
                    starts(hebrew, correct) == correctStarts + 1 && starts(hebrew, typo) == 0
            }
            await("corrected word saved without typo") {
                !storedHebrew().has(typo) && storedHebrew().optJSONArray(correct)?.optInt(1) == correctBefore + 1
            }

            launch("")
            onMain { type(typo); space(); type(typo); space() }
            await("two occurrences recorded") { draft() == "$typo $typo " && hebrew.count(typo) == 2 }
            move(typo.length)
            onMain { backspace(); type("ת") }
            move(typo.length + 1)
            await("correcting one occurrence preserves the other") {
                draft() == "$correct $typo " && hebrew.count(correct) == correctBefore + 2 && hebrew.count(typo) == 1
            }

            onMain { Prefs.update { it.copy(language = "en") } }
            launch("")
            onMain { type("teh"); space() }
            await("English typo initially counted") { draft() == "teh " && english.count("teh") == 1 }
            move(1)
            await("spelling suggestion available") { slots().contains("the") }
            onMain { ime.onSuggestion(slots().indexOf("the")) }
            await("selected correction transfers learning") {
                draft() == "the " && english.count("teh") == 0 && english.count("the") == theBefore + 2
            }
            onMain { space() }
            await("spacing a corrected word does not count it again") { draft() == "the  " && english.count("the") == theBefore + 2 }

            launch("", options = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            val teaCount = english.count("tea")
            onMain { type("teh"); space(); backspace(); backspace(); type("a"); space() }
            await("private field stays out of learning") {
                draft() == "tea " && english.count("teh") == 0 && english.count("tea") == teaCount
            }
        } finally {
            onMain {
                typos.forEach { (store, word) -> store.forget(word) }
                Prefs.update { saved }
            }
        }
        return "PASS: Hebrew manual corrections, independent occurrences, saved learning, suggestion corrections and private fields"
    }

    private fun checkAddressBarGlide() {
        val urlInput = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        val options = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        launch("https://example.test", inputType = urlInput, options = options)
        onMain { ime.currentInputConnection.setSelection(0, text().length) }
        await("address selected") { ime.currentInputConnection.getSelectedText(0)?.toString() == "https://example.test" }
        onMain {
            check(keyboard().gestureTyping && slots().isEmpty() && !field("learningAllowed").getBoolean(ime))
            touchGlide("how")
        }
        await("glide replaces selected address") { draft() == "how" && pendingSwipes() == 0 }
        onMain {
            check(slots().isEmpty())
            touchGlide("many")
        }
        await("second address-bar glide appends a word") { draft() == "how many" && pendingSwipes() == 0 }
        onMain {
            check(slots().isEmpty())
            ime.onText(" teh")
            ime.onKey(KeyDef(KeyType.SPACE, " "))
            check(draft() == "how many teh " && slots().isEmpty())
        }
    }

    private fun checkReportedPredictions() {
        val sentence = "Sometimes, when I type, or glide, there seems to be an issue "
        launch(sentence)
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val clipped = "where".map(centers::getValue).zip("edgre".map(centers::getValue)) { a, b ->
            Pt(a.x + (b.x - a.x) * 0.4f, a.y + (b.y - a.y) * 0.4f)
        }
        onMain {
            ime.onSwipeStart()
            ime.onSwipe(clipped, centers, 100f)
        }
        await("clipped where glide") { draft() == sentence + "where" && slots().getOrNull(1) == "where" }
        onMain { ime.currentInputConnection.setSelection(sentence.length + 2, sentence.length + 2) }
        await("original glide alternatives inside the word") {
            field("replacement").get(ime) != null && slots().contains("edge")
        }
        val wordEnd = sentence.length + "where".length
        onMain { ime.currentInputConnection.setSelection(wordEnd, wordEnd) }
        await("original glide alternatives at the terminal word end") {
            field("selEnd").getInt(ime) == wordEnd && text() == sentence + "where" &&
                field("replacement").get(ime) != null && slots().contains("edge")
        }
        onMain { ime.onSuggestion(slots().indexOf("edge")) }
        await("terminal replacement preserves surrounding text") { draft() == sentence + "edge" }

        launch(sentence + "edge")
        await("ordinary capitalization for constrained edge completions") {
            val offered = slots().filter { it.isNotBlank() }
            offered.any { it.startsWith("edge") } && offered.none { word -> word.drop(1).any { it.isUpperCase() } }
        }
        launch(sentence + "edge ")
        await("next words after a literal space") {
            field("replacement").get(ime) == null && field("currentWord").get(ime) == "" &&
                slots().any { it.isNotBlank() } && slots().none { it.startsWith("edge", true) }
        }
    }

    private fun checkMixedTyping() {
        launch("")
        onMain {
            ime.onKey(KeyDef(KeyType.SHIFT))
            touchGlide("not")
        }
        await("glided Not") { draft() == "Not" }
        onMain { touchGlide("a") } // A stationary touch on the a key.
        await("automatic space before a") { draft() == "Not a" }
        onMain { touchGlide("word") }
        await("automatic space before word") { draft() == "Not a word" }
        onMain { ime.onKey(KeyDef(KeyType.PERIOD, ".")) }
        await("period attached to the completed glide") { draft() == "Not a word." }

        launch("I will be ")
        onMain { touchGlide("there") }
        await("completed glide before taps") { text() == "I will be there" }
        onMain {
            touchGlide("i")
            touchGlide("n")
            ime.onKey(KeyDef(KeyType.COMMA, ","))
        }
        await("one space before a typed word, with no space before a comma") { draft() == "I will be there in," }

        launch("Then i")
        onMain { ime.onKey(KeyDef(KeyType.SPACE, " ")) }
        await("standalone i before space") { draft() == "Then I " }

        launch("Then i")
        onMain { ime.onKey(KeyDef(KeyType.PERIOD, ".")) }
        await("standalone i before punctuation") { draft() == "Then I." }

        launch("Then i")
        onMain { touchGlide("will") }
        await("standalone i before a glide", timeoutMs = 45_000) { draft() == "Then I will" }

        launch("2i")
        onMain { ime.onKey(KeyDef(KeyType.PERIOD, ".")) }
        await("i adjacent to a digit") { draft() == "2i." }
    }

    private fun checkWordReplacement() {
        launch("I will be ")
        onMain { touchGlide("there") }
        await("glide with alternatives", timeoutMs = 45_000) {
            text() == "I will be there" && field("stripCursor").getInt(ime) == text().length && slots().any { it.isNotBlank() && it != "there" }
        }
        onMain {
            ime.onKey(KeyDef(KeyType.SPACE, " "))
            ime.onText("tomorrow.")
        }
        await("more words after the glide") { draft() == "I will be there tomorrow." }
        onMain { ime.currentInputConnection.setSelection(12, 12) }
        await("original glide alternatives reopened") {
            field("replacement").get(ime) != null && slots().any { it.isNotBlank() } && !slots().contains("there")
        }
        onMain {
            val alternative = slots().first { it.isNotBlank() }
            ime.onSuggestion(slots().indexOf(alternative))
            check(draft() == "I will be $alternative tomorrow.")
        }

        onMain { Prefs.update { it.copy(suggestions = false, nextWords = false) } }
        val english = "First sentence. I saw teh, yesterday."
        launch(english)
        val caret = english.indexOf("teh") + 1
        onMain { ime.currentInputConnection.setSelection(caret, caret) }
        await("replacement with typing suggestions off") { slots().contains("the") }
        onMain {
            val choice = slots().indexOf("the")
            // Change text on the right of the caret before accepting the old suggestion.
            ime.currentInputConnection.deleteSurroundingText(0, 1)
            ime.onSuggestion(choice)
            check(draft() == english.replace("teh", "th"))
        }

        launch(english)
        onMain { ime.currentInputConnection.setSelection(caret, caret) }
        await("spelling replacement reopened") { slots().contains("the") }
        onMain { ime.onSuggestion(slots().indexOf("the")) }
        await("replacement preserved punctuation and remaining draft") { draft() == english.replace("teh", "the") }

        val hebrew = "אמרתי אניב, והמשכתי."
        launch(hebrew)
        val hebrewCaret = hebrew.indexOf("אניב") + 2
        onMain { ime.currentInputConnection.setSelection(hebrewCaret, hebrewCaret) }
        await("Hebrew word replacement") { slots().any { it.isNotBlank() } }
        onMain {
            val alternative = slots().first { it.isNotBlank() }
            ime.onSuggestion(slots().indexOf(alternative))
            check(draft() == hebrew.replace("אניב", alternative))
        }
        launch("Private word", options = 0x1000000)
        onMain { ime.currentInputConnection.setSelection(3, 3) }
        await("private word cursor move") { text() == "Pri" }
        onMain { check(slots().isEmpty() && field("replacement").get(ime) == null) }
        onMain { Prefs.update { it.copy(suggestions = true, nextWords = true) } }
    }
}
