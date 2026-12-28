package com.yboard.keyboard.ime

import android.Manifest
import android.app.KeyguardManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.icu.text.BreakIterator
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import com.yboard.keyboard.text.EmojiText
import com.yboard.keyboard.text.EditorPolicy
import com.yboard.keyboard.text.EmailHelper
import com.yboard.keyboard.text.MyWords
import android.view.inputmethod.InlineSuggestion
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import androidx.annotation.RequiresApi
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.YboardApp
import com.yboard.keyboard.keyboard.ClipboardPanel
import com.yboard.keyboard.keyboard.EmojiPanel
import com.yboard.keyboard.keyboard.EmojiSearchBar
import com.yboard.keyboard.keyboard.EnterType
import com.yboard.keyboard.keyboard.GridPadView
import com.yboard.keyboard.keyboard.KeyDef
import com.yboard.keyboard.keyboard.KeySounds
import com.yboard.keyboard.keyboard.KeyType
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.KeyboardView
import com.yboard.keyboard.keyboard.Layouts
import com.yboard.keyboard.keyboard.Mode
import com.yboard.keyboard.keyboard.ShiftState
import com.yboard.keyboard.keyboard.ThemeRender
import com.yboard.keyboard.keyboard.ThemesPanel
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.settings.OneHanded
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.Dictionary
import com.yboard.keyboard.text.EmojiSearch
import com.yboard.keyboard.text.PredictedPunctuation
import com.yboard.keyboard.text.PredictionContext
import com.yboard.keyboard.text.PredictionStats
import com.yboard.keyboard.text.SentenceContext
import com.yboard.keyboard.text.FingerMap
import com.yboard.keyboard.text.GlideRanking
import com.yboard.keyboard.local.LocalQwen
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.text.ScoredWord
import com.yboard.keyboard.text.Suggester
import com.yboard.keyboard.text.SwipeDecoder
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.text.WordLearning
import com.yboard.keyboard.text.WordReplacement
import com.yboard.keyboard.ui.MainActivity
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.Dictation
import com.yboard.keyboard.voice.DictationService
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.VoiceDraft
import com.yboard.keyboard.voice.VoiceTyping
import com.yboard.keyboard.voice.put
import com.yboard.keyboard.stickers.StickerShare
import com.yboard.keyboard.keyboard.TypeBar
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

class YboardIME : InputMethodService(), KeyboardView.Listener, ToolbarView.Listener {

    private var root: KeyboardRootView? = null
    private var settings: YboardSettings = YboardSettings()
    private var mode = Mode.LETTERS
    private var baseMode = Mode.LETTERS
    private var shift = ShiftState.OFF
    private var lastShiftTap = 0L
    private var lastSpaceTime = 0L
    private data class SuggestionSpace(val cursor: Int, val inserted: String)
    private var suggestionSpace: SuggestionSpace? = null
    private var editorInfo: EditorInfo? = null
    private var trace: TypingTrace? = null
    private var traceViewActive = false
    private var traceRestarting = false
    private var selecting = false
    private var clipboard: ClipboardManager? = null
    private val clips = mutableListOf<String>()
    private var offeredClipTimestamp: Long? = null

    // Cursor position reported by the app.
    private var selStart = -1
    private var selEnd = -1

    // Word engine.
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val dictionaries = HashMap<String, Dictionary?>()
    private val spellingSuggesters = HashMap<Pair<String, Boolean>, Suggester>()
    private val loading = HashSet<String>()
    private var decoder: SwipeDecoder? = null
    private var engineLanguage = ""
    private var enginePersonalized = false
    private var suggestionsAllowed = false
    private var learningAllowed = false
    /** Email boxes use your own words and finger map to read swipes, such as names, but nothing is learned there. */
    private var ownWordsAllowed = false
    private var predictionFieldActive = false
    private val wordLearning = WordLearning { word, amount, before ->
        if (learningAllowed) personalWords(MyWords.languageOf(word))?.record(word, amount, before) else null
    }

    /** Editor actions associated with suggestion indices ("" = empty slot). */
    private var slotWords: List<String> = emptyList()
    private var slotDisplay: List<String> = emptyList()
    private var typedSlot = -1
    /** The strip slot holding an emoji suggestion, or -1. */
    private var emojiSlot = -1
    /** In an email box: the ending each strip slot types (null = none). */
    private var emailChips: List<EmailHelper.Chip?> = emptyList()
    private var emailField = false
    /** Email boxes start in English. 🌐 changes that for the app's email boxes, until you use another box or app. */
    private var emailLanguage = "en"
    private var currentWord = ""
    private val rejected = HashSet<String>()

    private class AutoCorrection(val original: String, val fixed: String, val separator: String)
    private var lastAutoCorrect: AutoCorrection? = null

    /** Kept until the word is accepted or removed, so that [map] only learns from words you kept. */
    private class SwipePath(val map: FingerMap?, val points: List<Pt>, val keys: Map<Char, Pt>, val keyWidth: Float) {
        fun kept(word: String) { map?.learn(word, points, keys, keyWidth) }
    }
    private data class SwipeCommit(
        val word: String, val alternatives: List<String>, val cursor: Int?, val before: String, val path: SwipePath,
    ) {
        val others get() = alternatives.filter { it != word }
    }
    private data class RecentSwipe(val word: String, val before: String, val offset: Int?, val alternatives: List<String>)
    private val recentSwipes = ArrayDeque<RecentSwipe>()
    private var lastSwipe: SwipeCommit? = null
    private class PendingSwipe(val candidates: List<SwipeDecoder.Candidate>, val path: SwipePath, val traceId: Int?)
    private val pendingSwipes = ArrayDeque<PendingSwipe>()
    private val swipePending get() = pendingSwipes.isNotEmpty()

    // Backspace slide-to-delete-words.
    private var bsOrigin = -1
    private var bsText: CharSequence? = null

    /** The box of the keyboard's own that is open now, such as the one for searching emoji. */
    private var typeBar: TypeBar? = null
    private lateinit var stickers: StickerScreens

    // Voice typing in the open box, and the texts that wait above the keys for another one.
    private var voice: VoiceTyping? = null
    private var voiceBox: EditorInfo? = null
    private val dictations get() = (application as YboardApp).dictations
    private var offeredDictation: Dictation? = null
    private var dictationOfferedAt = 0L
    /** From opening the keyboard until you type. */
    private var offersDictation = false
    private var lastTypedAt = 0L
    private var lastDeletedAt = 0L

    private val settingsListener: (YboardSettings) -> Unit = { s -> onSettingsChanged(s) }
    private val expireClipboardOffer = Runnable { dismissClipboardOffer() }
    private val offerDictationLater = Runnable { offerDictation() }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (isInputViewShown) currentInputEditorInfo?.let(::offerClipboardText)
        captureClip()
    }

    // ------------------------------------------------------------ lifecycle

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        settings = Prefs.current
        stickers = StickerScreens(this, stickerHost)
        UserWords.setMyWords(settings.myWords)
        Prefs.addListener(settingsListener)
        clips.addAll(Prefs.clips())
        clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.addPrimaryClipChangedListener(clipListener)
        dictations.listener = ::onDictationChanged
        LocalQwen.init(this)
        QwenModel.addListener(modelListener)
        settings.enabledLanguages.forEach { ensureDictionary(it) }
        worker.execute { EmojiSearch.load(this) }
        if (settings.sound && settings.soundStyle != "system") KeySounds.warmUp(this)
        if (Build.VERSION.SDK_INT >= 31) {
            // Battery saver can switch blur off; the keyboard then becomes less see-through.
            try { getSystemService(WindowManager::class.java)?.addCrossWindowBlurEnabledListener(mainExecutor, blurListener) } catch (_: Exception) {}
        }
    }

    override fun onDestroy() {
        dismissClipboardOffer()
        stickers.destroy()
        leaveVoice()
        finishDictation()
        dictations.listener = null
        stopTrace()
        cancelAiPredictions()
        if (Build.VERSION.SDK_INT >= 31) {
            try { getSystemService(WindowManager::class.java)?.removeCrossWindowBlurEnabledListener(blurListener) } catch (_: Exception) {}
        }
        Prefs.removeListener(settingsListener)
        clipboard?.removePrimaryClipChangedListener(clipListener)
        worker.shutdown()
        aiExecutor.shutdownNow()
        QwenModel.removeListener(modelListener)
        LocalQwen.clearContext()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val r = KeyboardRootView(this, preview = false)
        r.keyboard.listener = this
        r.toolbar.listener = this
        root = r
        r.apply(settings)
        voice?.show()
        showDictations()
        updateGesture()
        refreshLayout()
        setupWindow()
        return r
    }

    private fun setupWindow() {
        val w = window?.window ?: return
        w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        if (Build.VERSION.SDK_INT >= 30) {
            // The keyboard window reaches the bottom of the screen. We paint our background
            // there too, and KeyboardRootView leaves room under the keys for the bottom bar.
            WindowCompat.setDecorFitsSystemWindows(w, false)
            w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            w.navigationBarColor = Color.TRANSPARENT
            w.isNavigationBarContrastEnforced = false
        }
        updateNavIcons()
    }

    private fun updateNavIcons() {
        val w = window?.window ?: return
        val v = root ?: return
        val theme = v.settings.theme
        val light = ThemeRender.isLight(ThemeRender.dominantColor(theme)) && theme.bgOpacity > 0.4f
        WindowCompat.getInsetsController(w, v).isAppearanceLightNavigationBars = light
        if (Build.VERSION.SDK_INT < 30) {
            @Suppress("DEPRECATION")
            w.navigationBarColor = ThemeRender.withAlpha(ThemeRender.dominantColor(theme), 1f)
        }
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    /**
     * Android 16+ lets a keyboard hide the bar Android draws under it (with the switch-keyboard
     * button that jumps to Gboard). Swiping back still closes the keyboard.
     */
    /** Liquid glass: blur the app behind the keyboard (Android 12+, if the phone allows it right now). */
    private fun applyBlur() {
        val r = root ?: return
        if (Build.VERSION.SDK_INT < 31) { r.blurActive = false; return }
        val w = window?.window ?: return
        val wm = getSystemService(WindowManager::class.java)
        val want = r.settings.theme.blur
        val ok = want > 0f && wm?.isCrossWindowBlurEnabled == true
        try {
            w.setBackgroundBlurRadius(if (ok) (want * resources.displayMetrics.density).toInt() else 0)
        } catch (_: Exception) {
        }
        r.blurActive = ok
    }

    private val blurListener = java.util.function.Consumer<Boolean> { applyBlur() }

    private fun applySystemBarChoice() {
        if (Build.VERSION.SDK_INT < 36) return
        val controller = window?.window?.insetsController ?: return
        try {
            if (settings.hideSystemBar) controller.hide(WindowInsets.Type.captionBar())
            else controller.show(WindowInsets.Type.captionBar())
        } catch (_: Exception) {
        }
    }

    override fun onWindowShown() {
        super.onWindowShown()
        applySystemBarChoice()
        applyBlur()
        // Re-read the bottom bar size each time (it changes with rotation and nav mode).
        root?.let { ViewCompat.requestApplyInsets(it) }
    }

    override fun onStartInput(info: EditorInfo, restarting: Boolean) {
        super.onStartInput(info, restarting)
        if (!restarting || !isVoiceBox(info)) leaveVoice()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val sameApp = info.packageName == editorInfo?.packageName
        val continuingEditor = restarting && predictionFieldActive && sameApp && info.fieldId == editorInfo?.fieldId
        if (!continuingEditor) wordLearning.clear()
        if (!continuingEditor || !canOffer(info)) dismissClipboardOffer()
        cancelAiPredictions()
        LocalQwen.clearContext()
        qwenResult = null
        qwenInput = null
        predictionFieldActive = false
        failedInput = null
        stopTrace()
        sprinkle = null
        sprinkleRound++
        ensureNamePairs()
        applySystemBarChoice()
        editorInfo = info
        if (!EditorPolicy.inlineAutofill(info.inputType, info.imeOptions)) clearAutofill()
        selecting = false
        selStart = info.initialSelStart
        selEnd = info.initialSelEnd
        suggestionSpace = null
        // Some apps start the box again after each sticker.
        if (!continuingEditor || !stickers.isOpen) closeScreens()
        baseMode = when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_DATETIME -> Mode.NUMBER
            InputType.TYPE_CLASS_PHONE -> Mode.PHONE
            else -> Mode.LETTERS
        }
        mode = baseMode
        shift = ShiftState.OFF
        suggestionsAllowed = fieldAllowsSuggestions(info)
        emailField = EditorPolicy.email(info.inputType)
        if (!emailField || !sameApp) emailLanguage = "en"
        LocalQwen.warmUp(this)
        ownWordsAllowed = (suggestionsAllowed || emailField) &&
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) == 0
        learningAllowed = suggestionsAllowed && ownWordsAllowed
        if (!learningAllowed) wordLearning.clear()
        predictionFieldActive = true
        traceViewActive = true
        traceRestarting = restarting
        typingTrace()?.let(::traceConfiguration)
        lastAutoCorrect = null
        lastSwipe = null
        clearReplacementSession()
        rejected.clear()
        root?.keyboard?.enterType = enterTypeFor(info)
        ensureDictionary(layoutLanguage())
        rebuildEngine()
        refreshLayout()
        updateAutoShift()
        updateSuggestions()
        if (!continuingEditor) offerClipboardText(info)
        voice?.show()
        if (!continuingEditor) offersDictation = true
        showDictations()
        stickers.onKeyboardOpened()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        dismissClipboardOffer()
        offersDictation = false
        main.removeCallbacks(offerDictationLater)
        suggestionSpace = null
        predictionFieldActive = false
        clearReplacementSession()
        LocalQwen.clearContext()
        voice?.onKeyboardClosed()
        finishDictation()
        cancelAiPredictions()
        qwenResult = null
        qwenInput = null
        failedInput = null
        stripBefore = null
        root?.keyboard?.cancelAllPointers()
        stopTrace()
        super.onFinishInputView(finishingInput)
    }

    override fun onFinishInput() {
        root?.toolbar?.resetShortcutMode()
        wordLearning.clear()
        dismissClipboardOffer()
        suggestionSpace = null
        predictionFieldActive = false
        clearReplacementSession()
        LocalQwen.clearContext()
        leaveVoice()
        finishDictation()
        stopTrace()
        super.onFinishInput()
        cancelAiPredictions()
        qwenResult = null
        qwenInput = null
        failedInput = null
        stripBefore = null
        clearAutofill()
    }

    // ------------------------------------------------- form filling (autofill)

    /** The current ones. Android only holds on to them weakly: without this, a memory clean-up loses them before they're drawn. */
    private var autofillSuggestions: List<InlineSuggestion> = emptyList()

    private fun clearAutofill() {
        autofillSuggestions = emptyList()
        root?.showAutofill(emptyList(), emptyList())
    }

    /** [offered]: Android sent a real suggestion, not only a pinned symbol. */
    private fun canShowInlineAutofill(offered: Boolean = false): Boolean = settings.autofillChips &&
        !voiceInStrip && currentInputEditorInfo?.let {
            EditorPolicy.inlineAutofill(it.inputType, it.imeOptions, offered)
        } == true

    /** Android asks which chips the keyboard can show; Yboard asks for ones styled like its keys. */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest? {
        if (!canShowInlineAutofill()) return null
        return try {
            AutofillChips.request(this, root?.settings?.theme ?: settings.theme)
        } catch (e: Exception) {
            android.util.Log.w("YboardAutofill", "request failed", e)
            null
        }
    }

    /** Suggestions arrived (or an empty list: hide them). */
    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        val list = response.inlineSuggestions
        val offered = list.any { !it.info.isPinned }
        if (!canShowInlineAutofill(offered)) {
            clearAutofill()
            return false
        }
        autofillSuggestions = list
        android.util.Log.i("YboardAutofill", "autofill chips: ${list.size}")
        if (list.isEmpty()) {
            root?.showAutofill(emptyList(), emptyList())
            return true
        }
        AutofillChips.inflate(this, list) { chips, pinned ->
            if (list === autofillSuggestions && canShowInlineAutofill(offered)) root?.showAutofill(chips, pinned)
        }
        return true
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        typingTrace()?.selection(currentInputConnection, oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        selStart = newSelStart
        selEnd = newSelEnd
        if (oldSelEnd != newSelEnd) {
            val returnedToWordEnd = replacement?.end == newSelEnd
            revisitWordEnd = if (newSelStart == newSelEnd && (newSelEnd < oldSelEnd || returnedToWordEnd))
                newSelEnd else -1
        }
        suggestionSpace?.let {
            if (newSelStart != it.cursor || newSelEnd != it.cursor) suggestionSpace = null
        }
        voice?.onSelectionChanged(newSelStart, newSelEnd)
        if (bsOrigin >= 0) return  // we're selecting words with the backspace slide
        if (predictionFieldActive && newSelStart == newSelEnd && wordLearning.maySettleAt(newSelEnd)) {
            currentInputConnection?.let { learningTarget(it, allowSelection = false) }?.let { editor ->
                if ((editor.cursor ?: newSelEnd) == newSelEnd && editor.after != null) {
                    wordLearning.moved(newSelEnd, editor.before, editor.after)
                }
            }
        }
        updateAutoShift()
        updateSuggestions()
    }

    private fun onSettingsChanged(s: YboardSettings) {
        cancelAiPredictions()
        qwenResult = null
        qwenInput = null
        settings = s
        typingTrace()?.let(::traceConfiguration)
        if (!s.learnWords) wordLearning.clear()
        UserWords.setMyWords(s.myWords)
        root?.apply(s)
        s.enabledLanguages.forEach { ensureDictionary(it) }
        rebuildEngine()
        refreshLayout()
        updateNavIcons()
        applySystemBarChoice()
        applyBlur()
        updateSuggestions()
        if (s.sound && s.soundStyle != "system") KeySounds.warmUp(this)
    }

    private fun typingTrace(): TypingTrace? {
        val recording = TypingDiagnostics.recording ?: return null
        val info = editorInfo ?: return null
        if (!traceViewActive || isPasswordField(info) || isPasswordField(currentInputEditorInfo)) return null
        return trace?.takeIf { it.recording == recording }
            ?: TypingTrace(recording, info, traceRestarting).also { trace = it }
    }

    private fun stopTrace() {
        trace?.event("editor_finished")
        trace = null
        traceViewActive = false
    }

    private fun traceConfiguration(trace: TypingTrace) = trace.event("configuration") {
        put("language", layoutLanguage())
        put("swipeTyping", settings.swipeTyping)
        put("suggestions", settings.suggestions)
        put("nextWords", settings.nextWords)
        put("learnWords", settings.learnWords)
        put("suggestionsAllowedInField", suggestionsAllowed)
        put("personalizationAllowedInField", learningAllowed)
        put("model", QwenModel.selected.label)
        put("modelReady", QwenModel.selectedState.ready)
    }

    private fun traceConnection(connection: InputConnection, source: String, relatedId: Int? = null): InputConnection =
        typingTrace()?.wrap(connection, source, relatedId) ?: connection

    private fun traceEditorAction(source: String, operation: String, action: () -> Unit) {
        val trace = typingTrace()
        val connection = currentInputConnection
        if (trace == null || connection == null) action() else trace.observe(connection, source, operation, action)
    }

    // ----------------------------------------------------------- word engine

    private fun fieldAllowsSuggestions(info: EditorInfo): Boolean {
        return EditorPolicy.suggestions(info.inputType)
    }

    private fun ensureDictionary(lang: String) {
        if (dictionaries.containsKey(lang) || !loading.add(lang)) return
        worker.execute {
            val d = Dictionary.load(this, lang)
            UserWords.get(this, lang).warmUp()
            main.post {
                loading.remove(lang)
                dictionaries[lang] = d
                UserWords.get(this, lang).dictionary = d
                if (lang == layoutLanguage()) {
                    engineLanguage = ""
                    rebuildEngine()
                }
                val replacingThisLanguage = replacement?.language == lang
                if (replacingThisLanguage) replacement = null
                if (lang == layoutLanguage() || replacingThisLanguage) updateSuggestions()
            }
        }
    }

    private fun rebuildEngine() {
        val lang = layoutLanguage()
        val personalized = settings.learnWords && ownWordsAllowed
        if (lang == engineLanguage && personalized == enginePersonalized && decoder != null) { updateGesture(); return }
        val dict = dictionaries[lang]
        val user = UserWords.get(this, lang)
        decoder = dict?.let { d ->
            SwipeDecoder { c ->
                user.swipeCandidates(d.startingWith(c), c, settings.learnWords && ownWordsAllowed)
            }
        }
        engineLanguage = if (dict != null) lang else ""
        enginePersonalized = personalized
        updateGesture()
    }

    private fun updateGesture() {
        root?.keyboard?.gestureTyping = settings.swipeTyping && editorInfo?.let { EditorPolicy.glide(it.inputType) } == true &&
            decoder != null && typeBar == null
    }

    private fun isWordChar(c: Char) = PredictionContext.isWordChar(c)

    /** The word right before the cursor (what you're typing now). */
    private fun wordBeforeCursor(snapshot: String? = null): String {
        val before = snapshot ?: suggestionText?.takeLast(48) ?: currentInputConnection?.getTextBeforeCursor(48, 0) ?: return ""
        var i = before.length
        while (i > 0 && isWordChar(before[i - 1])) i--
        return before.subSequence(i, before.length).toString().trimStart('\'', '’', '׳', '״')
    }

    private fun cursorInsideWord(): Boolean {
        val after = currentInputConnection?.getTextAfterCursor(1, 0)
        return !after.isNullOrEmpty() && after[0].isLetter()
    }

    private fun userWords() = UserWords.get(this, layoutLanguage())

    private fun personalWords(language: String = layoutLanguage()) =
        if (settings.learnWords && ownWordsAllowed) UserWords.get(this, language) else null

    private fun spellingSuggester(language: String): Suggester? {
        val dictionary = dictionaries[language] ?: return null
        val personal = personalWords(language)
        return spellingSuggesters.getOrPut(language to (personal != null)) {
            Suggester(dictionary, personal ?: UserWords.inMemory(language), language)
        }
    }

    private fun swipeWordBeforeCursor(): Boolean {
        val ls = lastSwipe ?: return false
        suggestionText?.let { return (ls.cursor == null || ls.cursor == selEnd) && it.endsWith(ls.word) }
        val connection = currentInputConnection ?: return false
        val target = editorTarget(connection, ls.word.length, afterLimit = 0) ?: return false
        return (ls.cursor == null || ls.cursor == (target.cursor ?: selEnd)) && target.before == ls.word
    }

    /** An [emoji] goes after the words. */
    private fun showStrip(words: List<String>, primary: Int, source: String, fitToWidth: Boolean = false, emoji: String? = null) {
        if (replacement != null) root?.toolbar?.cancelSuggestionPress()
        replacement = null
        stripBefore = suggestionText ?: currentInputConnection?.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString()
        stripCursor = selEnd
        modelNote = false
        slotWords = words + listOfNotNull(emoji)
        slotDisplay = slotWords
        emojiSlot = if (emoji == null) -1 else words.size
        emailChips = emptyList()
        root?.toolbar?.setSuggestions(slotWords, primary, fitToWidth)
        traceStrip(source, slotWords, primary, stripBefore)
    }

    /** The swiped word between the others it could be. */
    private fun showSwipeStrip(swipe: SwipeCommit) = showStrip(
        listOf(swipe.others.getOrElse(0) { "" }, swipe.word, swipe.others.getOrElse(1) { "" }), 1, "glide",
        emoji = emojiFor(swipe.before + swipe.word),
    )

    /** An emoji for the last word of [text]. */
    private fun emojiFor(text: String): String? =
        if (settings.emojiSuggest) EmojiSearch.forText(text)?.let { EmojiSearch.withLook(it, settings.emojiLook) } else null

    private fun traceStrip(source: String, words: List<String>, primary: Int, before: String? = null) {
        typingTrace()?.strip(source, words, primary, before, selEnd)
    }

    private fun scoredWords(words: List<ScoredWord>) = JSONArray(words.map {
        JSONObject().put("word", it.word).put("score", it.score.takeIf(Double::isFinite))
    })

    // Other AI features keep their own worker. Typing and glide probabilities use the selected local model.
    private val aiExecutor = Executors.newSingleThreadExecutor()
    private var localRound = 0L
    private var localPending: Runnable? = null
    private var qwenInput: SentenceContext.Input? = null
    private var qwenRequested: SentenceContext.Input? = null
    private var qwenResult: LocalQwen.Result? = null
    private var failedInput: SentenceContext.Input? = null
    private var retryAfter = 0L
    private var stripBefore: String? = null
    private var stripCursor = -1
    private var suggestionText: String? = null
    private var replacement: Replacement? = null
    private var revisitWordEnd = -1
    private var modelNote = false
    private var modelNoteAction = false
    private var predictionModel = QwenModel.selected
    private var predictionModelReady = QwenModel.selectedState.ready
    private val modelListener: () -> Unit = {
        val catalog = QwenModel.state.value
        val selected = catalog.selected
        val ready = catalog[selected].ready
        if (predictionModel != selected || predictionModelReady != ready) {
            predictionModel = selected
            predictionModelReady = ready
            cancelAiPredictions()
            qwenInput = null
            qwenResult = null
            lastSwipe = null
            typingTrace()?.let(::traceConfiguration)
        }
        failedInput = null
        updateSuggestions()
    }

    private fun cancelAiPredictions() {
        resetPredictionRequests()
        preparedSwipe = null
        LocalQwen.cancel()
    }

    private fun resetPredictionRequests() {
        if (qwenRequested != null) typingTrace()?.event("prediction_cancelled") { put("requestId", localRound) }
        localRound++
        localPending?.let { main.removeCallbacks(it) }
        localPending = null
        qwenRequested = null
        if (swipePending) {
            typingTrace()?.event("glide_cancelled") { put("gestureIds", JSONArray(pendingSwipes.mapNotNull { it.traceId })) }
            pendingSwipes.clear()
            clearStrip()
        }
    }

    private fun typingContextActive() = predictionFieldActive && !voiceInStrip &&
        typeBar == null && mode != Mode.NUMBER && mode != Mode.PHONE

    private fun localAllowed() = suggestionsAllowed && learningAllowed && selStart == selEnd && typingContextActive()

    private fun glideAllowed(): Boolean {
        val info = editorInfo ?: return false
        return settings.swipeTyping && EditorPolicy.glide(info.inputType) &&
            (localAllowed() || EditorPolicy.address(info.inputType) && typingContextActive())
    }

    private fun glideTarget(connection: InputConnection) =
        editorTarget(connection, allowSelection = editorInfo?.let { EditorPolicy.address(it.inputType) } == true)

    /** In an email box, a swipe or the letter after one can go on with the address instead of starting a new word. */
    private fun sameAddress(last: Char, next: Char): Boolean = emailField &&
        EmailHelper.sameAddress(last, next, webPage = editorInfo?.let { EditorPolicy.webEmail(it.inputType) } == true)

    private fun localInput(): SentenceContext.Input? {
        if (selStart != selEnd || selEnd < 0) return null
        val before = suggestionText ?: currentInputConnection?.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString() ?: return null
        return SentenceContext.capture(before, selEnd)
    }

    private fun showModelNote(text: String) {
        clearStrip()
        modelNote = true
        modelNoteAction = text == "Download model" || text == "Model unavailable"
        root?.toolbar?.setSuggestions(listOf("", text, ""), -1)
        traceStrip("status", listOf("", text, ""), -1)
    }

    private fun renderLocal(input: SentenceContext.Input): Boolean {
        val model = modelWords(input)
        if (input.prefix.isNotEmpty()) return renderTypingSuggestions(input.prefix, input.before, model)
        val words = if (model.isEmpty()) emptyList() else
            Suggester.completions("", model, dictionaries[layoutLanguage()], personalWords(), input.before)
        val prediction = qwenResult?.takeIf { qwenInput == input }
        val mark = prediction?.let { PredictedPunctuation.best(input.before, it.candidates, it.punctuation) }
            ?.takeIf { PredictedPunctuation.canInsertBefore(currentInputConnection?.getTextAfterCursor(1, 0)?.firstOrNull()) }
        return renderTypingStrip("", input.before, words, "next_word", mark)
    }

    private fun renderTypingSuggestions(prefix: String, before: String, model: List<ScoredWord> = emptyList()): Boolean {
        val suggester = if (prefix.isNotEmpty() && before.getOrNull(before.length - prefix.length - 1)?.isDigit() != true)
            spellingSuggester(MyWords.languageOf(prefix)) else null
        val words = Suggester.completions(prefix, model, dictionaries[layoutLanguage()], personalWords(), before.dropLast(prefix.length))
        val listed = suggester?.dictionaryCompletions(prefix).orEmpty()
        val completions = if (words.any { it.length > prefix.length }) (words + listed).distinctBy(Dictionary::normalize)
            else listed.ifEmpty { words }
        val corrections = suggester?.corrections(prefix, allowCompletion = true).orEmpty()
        if (corrections.isNotEmpty()) {
            val mixed = (corrections.take(1) + completions.take(1) + corrections.drop(1) + completions.drop(1))
                .distinctBy(Dictionary::normalize)
            return renderTypingStrip(prefix, before, mixed, "spelling")
        }
        return renderTypingStrip(prefix, before, completions, if (prefix.isEmpty()) "next_word" else "completion")
    }

    private fun renderTypingStrip(
        prefix: String, before: String, words: List<String>, source: String, punctuation: String? = null,
    ): Boolean {
        val emoji = emojiFor(before)
        if (words.isEmpty() && punctuation == null && emoji == null) return false
        if (root?.toolbar?.suggestionTouchActive == true) {
            val round = localRound
            main.postDelayed({ if (round == localRound) updateSuggestions() }, 32)
            return true
        }
        val nextWord = source == "next_word"
        val cased = words.take(if (nextWord) 6 else 3).map { word ->
            if (prefix.isEmpty() && shift != ShiftState.OFF && layoutLanguage() == "en")
                word.replaceFirstChar { it.uppercaseChar() }
            else word
        }
        currentWord = prefix
        typedSlot = -1
        if (nextWord) {
            val ordered = if (cased.size >= 2) listOf(cased[1], cased[0]) + cased.drop(2) else cased
            showStrip(ordered + listOfNotNull(punctuation), minOf(cased.size, 2) - 1, source, fitToWidth = true, emoji)
        } else {
            // An emoji takes the place of the third word.
            val shown = listOf(1, 0, 2).map { cased.getOrElse(it) { "" } }.take(if (emoji == null) 3 else 2)
            showStrip(shown, 1, source, emoji = emoji)
        }
        return true
    }

    /** The model's answer for the word being typed, or nothing while it is on the way. */
    private fun modelWords(input: SentenceContext.Input): List<ScoredWord> =
        if (qwenInput?.sameWord(input) == true) qwenResult?.candidates.orEmpty() else emptyList()

    private fun requestLocal(input: SentenceContext.Input) {
        if (!QwenModel.selectedState.ready) return
        val requested = qwenRequested
        if (requested?.sameWord(input) == true && input.prefix.startsWith(requested.prefix, true)) return
        val prior = qwenInput
        if (prior?.sameWord(input) == true && input.prefix.startsWith(prior.prefix, true) &&
            Suggester.completions(input.prefix, modelWords(input), dictionaries[layoutLanguage()])
                .any { it.length > input.prefix.length }) return
        if (prior == input) return
        if (failedInput == input && SystemClock.elapsedRealtime() < retryAfter) return
        cancelAiPredictions()
        val round = localRound
        qwenRequested = input
        val pending = Runnable {
            if (round != localRound || !localAllowed()) return@Runnable
            typingTrace()?.event("prediction_requested") {
                put("requestId", round)
                put("context", input.context)
                put("prefix", input.prefix)
            }
            LocalQwen.predict(input.context, input.prefix) { result ->
                if (round != localRound || !localAllowed()) return@predict
                qwenRequested = null
                typingTrace()?.event("prediction_result") {
                    put("requestId", round)
                    put("elapsedMs", result.getOrNull()?.elapsedMs)
                    put("candidates", result.getOrNull()?.let { scoredWords(it.candidates) })
                    put("punctuation", result.getOrNull()?.let { scoredWords(it.punctuation) })
                    put("error", result.exceptionOrNull()?.javaClass?.simpleName)
                }
                val now = localInput() ?: return@predict
                if (!now.sameWord(input) || cursorInsideWord()) return@predict
                result.onSuccess { output ->
                    qwenInput = input
                    qwenResult = output
                    PredictionStats.time("qwen", output.elapsedMs)
                    val rendered = renderLocal(now)
                    if (now.prefix != input.prefix) requestLocal(now)
                    else if (!rendered) showModelNote("No prediction")
                }.onFailure {
                    failedInput = now
                    retryAfter = SystemClock.elapsedRealtime() + 3000
                    if (!renderLocal(now)) showModelNote("Model unavailable")
                }
            }
        }
        localPending = pending
        main.postDelayed(pending, 15)
    }

    /** [before] is the text in front of [text], or null when it is not known. */
    private fun learnAccepted(text: String, start: Int?, amount: Int = 1, before: String? = null) {
        if (!settings.learnWords || !learningAllowed) return
        val offset = start?.takeIf { it >= 0 }
        LEARNED_TOKEN.findAll(text).forEach { token ->
            val within = text.substring(0, token.range.first)
            wordLearning.confirm(offset?.plus(token.range.first), token.value, amount,
                if (before != null) before + within else within.takeIf { it.isNotBlank() })
        }
    }

    /** How your finger moves depends on the language, one or two hands, and an upright or wide screen. */
    private fun fingerMap(): FingerMap? {
        if (!settings.learnWords || !ownWordsAllowed) return null
        val wide = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return FingerMap.get(this, "${layoutLanguage()} ${settings.oneHanded} ${if (wide) "wide" else "upright"}")
    }

    private fun learnFinger(swipe: SwipeCommit, word: String) {
        if (settings.learnWords && learningAllowed) swipe.path.kept(word)
    }

    private fun acceptSwipe() {
        val swipe = lastSwipe ?: return
        if (swipeWordBeforeCursor()) {
            typingTrace()?.event("glide_kept") { put("word", swipe.word) }
            learnAccepted(swipe.word, (swipe.cursor ?: selEnd) - swipe.word.length, before = swipe.before)
            learnFinger(swipe, swipe.word)
        }
        lastSwipe = null
    }

    private fun clearStrip() {
        if (replacement != null) root?.toolbar?.cancelSuggestionPress()
        replacement = null
        modelNote = false
        slotWords = emptyList()
        emojiSlot = -1
        typedSlot = -1
        currentWord = ""
        stripBefore = null
        stripCursor = -1
        root?.toolbar?.setSuggestions(emptyList(), -1)
        traceStrip("cleared", emptyList(), -1)
    }

    /** Email boxes: common endings in the strip. Right after a swipe, the best ending between the other words it could be. */
    private fun showEmailChips() {
        val token = EmailHelper.token(currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
        var chips = if (emailLayout()) EmailHelper.chips(token) else listOf(null, null, null)
        var words = chips.map { it?.text ?: "" }
        val swipe = lastSwipe?.takeIf { swipeWordBeforeCursor() }
        if (swipe != null && swipe.others.isNotEmpty() && settings.suggestions && '@' !in token) {
            chips = listOf(null, chips[1], null)
            words = listOf(swipe.others[0], chips[1]?.text ?: swipe.word, swipe.others.getOrElse(1) { "" })
        }
        if (words.all { it.isEmpty() }) { clearStrip(); return }
        currentWord = ""
        typedSlot = -1
        showStrip(words, 1, "email")
        emailChips = chips
    }

    private fun updateSuggestions() {
        if (!predictionFieldActive) { clearStrip(); return }
        if (swipePending) return
        val started = SystemClock.elapsedRealtime()
        try {
            if (suggestionsAllowed && settings.suggestions && !voiceInStrip && typeBar == null && selStart == selEnd)
                suggestionText = currentInputConnection?.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString()
            updateSuggestionsNow()
        } finally {
            suggestionText = null
            PredictionStats.time("local", SystemClock.elapsedRealtime() - started)
        }
    }

    private fun updateSuggestionsNow() {
        if (voiceInStrip || sprinkleNote()) { cancelAiPredictions(); return }
        if (emailField && typeBar == null && selStart == selEnd) { cancelAiPredictions(); showEmailChips(); return }
        if (!localAllowed()) { cancelAiPredictions(); clearStrip(); return }
        val insideWord = cursorInsideWord()
        if ((insideWord || revisitWordEnd == selEnd && selEnd >= 0) && showWordReplacement()) return
        if (!settings.suggestions) { cancelAiPredictions(); clearStrip(); return }
        if (swipeWordBeforeCursor()) {
            currentWord = ""
            showSwipeStrip(lastSwipe!!)
            return
        }
        lastSwipe = null
        if (insideWord) { cancelAiPredictions(); clearStrip(); return }
        val input = localInput()
        if (input == null || input.context.isBlank() && input.prefix.isEmpty()) { cancelAiPredictions(); clearStrip(); return }
        if (input.prefix.isEmpty() && !settings.nextWords) { cancelAiPredictions(); clearStrip(); return }
        if (qwenInput?.sameWord(input) == false) { qwenInput = null; qwenResult = null }
        if (!renderLocal(input)) {
            val model = QwenModel.selectedState
            val engine = LocalQwen.status.value
            showModelNote(when {
                !model.ready -> if (model.downloading) "Downloading model…" else "Download model"
                qwenInput == input -> "No prediction"
                engine.model == predictionModel && engine.loading -> "Loading model…"
                else -> "Predicting…"
            })
        }
        requestLocal(input)
    }

    /** Fixes the word before the cursor (if it looks like a typo) and adds [separator]. */
    /** The text shortcut [word] expands to ("omw" -> "On my way!"), or null. */
    private fun shortcutFor(word: String): String? =
        if (settings.shortcutsOn && word.isNotEmpty()) com.yboard.keyboard.text.Shortcuts.find(word, settings.shortcuts) else null

    private fun applyAutoCorrect(separator: String): Boolean {
        if (!suggestionsAllowed) return false
        if (selStart != selEnd || typeBar != null) return false
        val connection = currentInputConnection ?: return false
        val w = wordBeforeCursor()
        if (w.isEmpty() || cursorInsideWord()) return false
        if (Dictionary.normalize(w) in rejected) return false
        // Text shortcuts first, then typo fixes.
        val fix = shortcutFor(w) ?: return false
        if (fix == w) return false
        val ic = traceConnection(connection, "text_shortcut")
        ic.beginBatchEdit()
        val committed = ic.deleteSurroundingText(w.length, 0) && ic.commitText(fix + separator, 1)
        ic.endBatchEdit()
        if (!committed) return false
        lastAutoCorrect = AutoCorrection(w, fix, separator)
        return true
    }

    /** Called when a word is finished by space / punctuation / enter. */
    private fun finishWord(separator: String, target: EditorTarget?): Boolean {
        val wasSwipe = swipeWordBeforeCursor()
        acceptSwipe()
        if (wasSwipe) return false
        val typed = wordBeforeCursor(target?.before)
        val before = target?.before?.dropLast(typed.length)
        val start = (target?.cursor ?: selEnd).minus(typed.length).takeIf { it >= 0 }
        if (typed == "i" && capitalizeTypedPronoun(separator)) {
            learnAccepted("I", start, before = before)
            return true
        }
        if (applyAutoCorrect(separator)) {
            lastAutoCorrect?.let {
                trackLearningEdit(target, it.fixed + separator, deleteBefore = typed.length)
                learnAccepted(it.fixed, start, before = before)
            }
            return true
        }
        if (settings.learnWords && learningAllowed && typed.isNotEmpty() &&
            (target?.selected?.isEmpty() ?: (selStart == selEnd))) {
            val insideWord = target?.after?.let { it.firstOrNull()?.let(::isWordElement) == true } ?: cursorInsideWord()
            if (!insideWord) wordLearning.confirm(start, typed, before = before)
        }
        return false
    }

    // ------------------------------------------------------------- state

    private fun enterTypeFor(info: EditorInfo): EnterType {
        if ((info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return EnterType.NEWLINE
        if (isMultiLine(info)) return EnterType.NEWLINE
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> EnterType.GO
            EditorInfo.IME_ACTION_SEARCH -> EnterType.SEARCH
            EditorInfo.IME_ACTION_SEND -> EnterType.SEND
            EditorInfo.IME_ACTION_NEXT -> EnterType.NEXT
            EditorInfo.IME_ACTION_DONE -> EnterType.DONE
            else -> EnterType.NEWLINE
        }
    }

    private fun isMultiLine(info: EditorInfo) =
        (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

    private fun refreshLayout() {
        val kv = root?.keyboard ?: return
        val email = emailLayout()
        val layout = Layouts.build(
            mode, layoutLanguage(), settings.numberRow, multiLang = settings.languagesIn(email).size > 1, email = email,
        )
        if (layout != kv.layoutDef) kv.setLayout(layout)
        kv.shiftState = shift
    }

    private fun emailLayout() = emailField && settings.emailHelpers

    /** The language of the letters on screen. */
    private fun layoutLanguage() =
        if (emailLayout()) emailLanguage.takeIf { it in settings.languagesIn(emailBox = true) } ?: "en"
        else settings.activeLanguage

    private fun setShift(s: ShiftState) {
        shift = s
        root?.keyboard?.shiftState = s
    }

    private fun updateAutoShift() {
        if (shift == ShiftState.LOCKED) return
        val info = editorInfo ?: return
        if (!settings.autoCaps || mode != Mode.LETTERS || layoutLanguage() != "en") return
        val ic = currentInputConnection ?: return
        val caps = ic.getCursorCapsMode(info.inputType) != 0
        setShift(if (caps) ShiftState.ON else ShiftState.OFF)
    }

    // ------------------------------------------------------- key handling

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.isPrintingKey || keyCode == KeyEvent.KEYCODE_DEL || keyCode == KeyEvent.KEYCODE_ENTER) {
            dismissOffers()
            typingTrace()?.event("hardware_key") {
                put("key", KeyEvent.keyCodeToString(keyCode))
                put("unicode", event.unicodeChar)
                put("modifiers", event.metaState)
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKey(key: KeyDef) {
        typingTrace()?.event("key_tap") {
            put("key", key.type.name)
            put("output", key.output)
            put("shift", shift.name)
            put("ownBox", typeBar != null)
        }
        dismissWordReplacement()
        stripBefore = null
        if (swipePending) cancelAiPredictions()
        voice?.onTyping()
        if (typeBar?.let { typeInto(it, key) } == true) return
        if (key.type != KeyType.BACKSPACE) lastAutoCorrect = null
        when (key.type) {
            KeyType.CHAR, KeyType.COMMA, KeyType.PERIOD -> commitChar(key.output)
            KeyType.SPACE -> handleSpace()
            KeyType.BACKSPACE -> handleBackspace()
            KeyType.ENTER -> handleEnter()
            KeyType.SHIFT -> handleShiftTap()
            KeyType.SYMBOLS -> { mode = Mode.SYMBOLS; refreshLayout() }
            KeyType.SYMBOLS2 -> { mode = Mode.SYMBOLS2; refreshLayout() }
            KeyType.LETTERS -> { mode = Mode.LETTERS; refreshLayout(); updateAutoShift() }
            KeyType.GLOBE -> switchLanguage()
        }
    }

    override fun onText(text: String) {
        typingTrace()?.event("long_press_text") {
            put("text", text)
            put("ownBox", typeBar != null)
        }
        dismissWordReplacement()
        voice?.onTyping()
        cancelAiPredictions()
        typeBar?.let { it.type(text); return }
        commitTextKey(text)
    }

    private fun commitTextKey(text: String) {
        dismissOffers()
        lastAutoCorrect = null
        val ic = traceConnection(currentInputConnection ?: return, "typing")
        val prependSpace = text.firstOrNull()?.isLetterOrDigit() == true && swipeWordBeforeCursor() &&
            !sameAddress(lastSwipe!!.word.last(), text.first())
        val replacedSpace = replaceSuggestionSpace(ic, text)
        if (!replacedSpace) {
            val target = learningTarget(ic, captureNewWord = text in PUNCTUATION)
            val finished = if (text in PUNCTUATION) finishWord(text, target) else {
                acceptSwipe()
                text.firstOrNull()?.let { !isWordElement(it) } == true && capitalizeTypedPronoun(text)
            }
            val inserted = if (prependSpace) " $text" else text
            if (!finished && ic.commitText(inserted, 1)) trackLearningEdit(target, inserted, manual = true)
        }
        finishTextKey(replacedSpace)
    }

    private fun commitChar(s: String) {
        val upper = mode == Mode.LETTERS && layoutLanguage() == "en" && shift != ShiftState.OFF && s.length == 1
        commitTextKey(if (upper) s.uppercase() else s)
    }

    private fun finishTextKey(replacedSpace: Boolean) {
        if (shift == ShiftState.ON) setShift(ShiftState.OFF)
        lastSpaceTime = 0
        if (replacedSpace) {
            // The cursor stayed in place, so the editor may skip its selection callback.
            updateAutoShift()
            updateSuggestions()
        }
    }

    private fun handleSpace() {
        dismissOffers()
        suggestionSpace = null
        val ic = traceConnection(currentInputConnection ?: return, "space")
        val now = SystemClock.uptimeMillis()
        if (settings.doubleSpacePeriod && now - lastSpaceTime < 700) {
            val before = ic.getTextBeforeCursor(2, 0)
            if (before != null && before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                val target = learningTarget(ic)
                ic.beginBatchEdit()
                if (ic.deleteSurroundingText(1, 0) && ic.commitText(". ", 1)) {
                    trackLearningEdit(target, ". ", deleteBefore = 1)
                }
                ic.endBatchEdit()
                lastSpaceTime = 0
                return
            }
        }
        val target = learningTarget(ic, captureNewWord = true)
        if (!finishWord(" ", target) && ic.commitText(" ", 1)) trackLearningEdit(target, " ", manual = true)
        lastSpaceTime = now
    }

    private fun handleBackspace() {
        dismissOffers()
        lastDeletedAt = SystemClock.uptimeMillis()
        suggestionSpace = null
        val ic = traceConnection(currentInputConnection ?: return, "backspace")
        val target = learningTarget(ic)
        lastSpaceTime = 0
        // Backspace right after an autocorrect puts back what you typed.
        lastAutoCorrect?.let { ac ->
            lastAutoCorrect = null
            val expect = ac.fixed + ac.separator
            if (ic.getTextBeforeCursor(expect.length, 0)?.toString() == expect) {
                ic.beginBatchEdit()
                val committed = ic.deleteSurroundingText(expect.length, 0) && ic.commitText(ac.original, 1)
                ic.endBatchEdit()
                rejected.add(Dictionary.normalize(ac.original))
                if (committed) {
                    trackLearningEdit(target, ac.original, deleteBefore = expect.length)
                    wordLearning.confirm((target?.cursor ?: selEnd) - expect.length, ac.original,
                        before = target?.before?.dropLast(expect.length))
                }
                return
            }
        }
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            if (ic.commitText("", 1)) trackLearningEdit(target, "", manual = true)
            return
        }
        // Backspace right after a swiped word deletes the whole word, like Gboard.
        if (swipeWordBeforeCursor()) {
            val w = lastSwipe!!.word
            lastSwipe = null
            if (ic.deleteSurroundingText(w.length, 0)) trackLearningEdit(target, "", deleteBefore = w.length)
            return
        }
        val before = ic.getTextBeforeCursor(32, 0)
        if (before.isNullOrEmpty()) {
            traceEditorAction("backspace", "send_delete_key") { sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL) }
            return
        }
        // Delete one whole character, including multi-part emoji like 👩‍💻 or flags.
        val text = before.toString()
        val bi = BreakIterator.getCharacterInstance()
        bi.setText(text)
        val start = bi.preceding(text.length)
        val count = if (start == BreakIterator.DONE) 1 else (text.length - start).coerceAtLeast(1)
        if (ic.deleteSurroundingText(count, 0)) trackLearningEdit(target, "", deleteBefore = count, manual = true)
    }

    private fun handleEnter() {
        dismissOffers()
        suggestionSpace = null
        val ic = traceConnection(currentInputConnection ?: return, "enter")
        val info = editorInfo
        val type = root?.keyboard?.enterType ?: EnterType.NEWLINE
        lastSpaceTime = 0
        // Finish the current word first (autocorrect it if needed), without adding a separator.
        finishWord("", learningTarget(ic, captureNewWord = true))
        when {
            type != EnterType.NEWLINE && info != null ->
                ic.performEditorAction(info.imeOptions and EditorInfo.IME_MASK_ACTION)
            else -> traceEditorAction("enter", "send_enter") { sendKeyChar('\n') }
        }
    }

    private fun handleShiftTap() {
        if (mode != Mode.LETTERS) return
        val now = SystemClock.uptimeMillis()
        val next = when (shift) {
            ShiftState.OFF -> ShiftState.ON
            ShiftState.ON -> if (now - lastShiftTap < 350) ShiftState.LOCKED else ShiftState.OFF
            ShiftState.LOCKED -> ShiftState.OFF
        }
        lastShiftTap = now
        setShift(next)
    }

    private fun switchLanguage() {
        val langs = settings.languagesIn(emailLayout())
        if (langs.size < 2) return
        val next = langs[(langs.indexOf(layoutLanguage()) + 1) % langs.size]
        mode = Mode.LETTERS
        if (emailLayout()) emailLanguage = next
        Prefs.update { it.copy(language = next) }
        // For when only the email box's language changed.
        rebuildEngine()
        refreshLayout()
        if (next != "en") setShift(ShiftState.OFF) else updateAutoShift()
    }

    // Nothing in Yboard ever switches to another keyboard app: the 🌐 key only flips
    // between English and Hebrew, and holding space / 🌐 does nothing special.
    override fun onLongPress(key: KeyDef): Boolean = when (key.type) {
        KeyType.SHIFT -> { if (mode == Mode.LETTERS) setShift(ShiftState.LOCKED); true }
        KeyType.COMMA -> { if (typeBar == null) openEmoji(); true }
        else -> false
    }

    override fun onCursorMove(steps: Int) {
        suggestionSpace = null
        voice?.onTyping()
        cancelAiPredictions()
        qwenResult = null
        qwenInput = null
        val code = if (steps > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
        traceEditorAction("spacebar_cursor", KeyEvent.keyCodeToString(code)) {
            repeat(abs(steps)) { sendDownUpKeyEvents(code) }
        }
    }

    override fun onOneHanded(action: Int) {
        Prefs.update {
            it.copy(
                oneHanded = if (action == KeyboardView.ONE_HANDED_EXIT) OneHanded.OFF
                else if (it.oneHanded == OneHanded.LEFT) OneHanded.RIGHT else OneHanded.LEFT
            )
        }
    }

    // --------------------------------------------------------- swipe typing

    private data class PreparedSwipe(val connection: InputConnection, val target: EditorTarget, val ticket: Long)
    private var preparedSwipe: PreparedSwipe? = null

    override fun onSwipeStart() {
        typingTrace()?.event("glide_started")
        dismissOffers()
        preparedSwipe = null
        dismissWordReplacement()
        if (swipePending || !glideAllowed() || !QwenModel.selectedState.ready) return
        val connection = currentInputConnection ?: return
        val target = glideTarget(connection) ?: return
        val before = if (isStandalonePronoun(target)) target.before.dropLast(1) + "I" else target.before
        val context = swipeContext(before, target.cursor ?: selEnd)
        resetPredictionRequests()
        preparedSwipe = PreparedSwipe(connection, target, LocalQwen.prepare(context))
    }

    override fun onSwipeCancel() {
        typingTrace()?.event("glide_touch_cancelled")
    }

    override fun onSwipe(path: List<Pt>, keyCenters: Map<Char, Pt>, keyWidth: Float) {
        val preparation = preparedSwipe
        preparedSwipe = null
        voice?.onTyping()
        val trace = typingTrace()
        val traceId = trace?.nextId()
        trace?.event("glide_path") {
            put("gestureId", traceId)
            put("language", layoutLanguage())
            put("path", JSONArray(path.map { JSONArray(listOf(it.x, it.y)) }))
            put("keyCenters", JSONObject(keyCenters.mapKeys { it.key.toString() }.mapValues { JSONArray(listOf(it.value.x, it.value.y)) }))
            put("keyWidth", keyWidth.toDouble())
        }
        if (!glideAllowed()) {
            trace?.event("glide_discarded") { put("gestureId", traceId); put("reason", "glide_disabled") }
            return
        }
        val model = QwenModel.selectedState
        if (!model.ready) {
            trace?.event("glide_discarded") { put("gestureId", traceId); put("reason", "model_unavailable") }
            showModelNote(if (model.downloading) "Downloading model…" else "Download model")
            return
        }
        val finger = SwipePath(fingerMap(), path, keyCenters, keyWidth)
        val offsets = finger.map?.offsets(keyCenters, keyWidth).orEmpty()
        val decoded = decoder?.decodeForGlide(path, keyCenters, keyWidth, offsets).orEmpty()
        val candidates = GlideRanking.eligible(decoded)
        trace?.event("glide_decoded") {
            put("gestureId", traceId)
            put("candidates", JSONArray(decoded.map {
                JSONObject().put("word", it.word).put("cost", it.cost.takeIf(Float::isFinite)).put("recovered", it.recovered)
            }))
            put("offsets", JSONObject(offsets.mapKeys { it.key.toString() }.mapValues { JSONArray(listOf(it.value.x, it.value.y)) }))
            put("scoredCount", candidates.size)
            put("aheadInQueue", pendingSwipes.size)
        }
        if (candidates.isEmpty()) return
        val swipe = PendingSwipe(candidates, finger, traceId)
        if (swipePending) {
            pendingSwipes.addLast(swipe)
            return
        }
        resetPredictionRequests()
        pendingSwipes.addLast(swipe)
        showModelNote("Reading swipe…")
        recognizeNextSwipe(preparation)
    }

    private data class EditorTarget(val before: String, val after: String?, val cursor: Int?, val selected: String = "")

    private fun editorTarget(
        connection: InputConnection,
        limit: Int = SentenceContext.READ_LIMIT,
        afterLimit: Int = 32,
        allowSelection: Boolean = false,
    ): EditorTarget? {
        if (Build.VERSION.SDK_INT >= 31) {
            connection.getSurroundingText(limit, afterLimit, 0)?.let { text ->
                if (!allowSelection && text.selectionStart != text.selectionEnd) return null
                return EditorTarget(
                    text.text.subSequence(0, text.selectionStart).toString(),
                    text.text.subSequence(text.selectionEnd, text.text.length).toString(),
                    text.offset.takeIf { it >= 0 }?.plus(text.selectionStart),
                    text.text.subSequence(text.selectionStart, text.selectionEnd).toString(),
                )
            }
        }
        val selected = connection.getSelectedText(0)?.toString().orEmpty()
        if (!allowSelection && selected.isNotEmpty()) return null
        val before = connection.getTextBeforeCursor(limit, 0)?.toString() ?: return null
        return EditorTarget(before, connection.getTextAfterCursor(afterLimit, 0)?.toString(), null, selected)
    }

    private fun learningTarget(
        connection: InputConnection,
        captureNewWord: Boolean = false,
        allowSelection: Boolean = true,
    ): EditorTarget? {
        if (!settings.learnWords || !learningAllowed || (wordLearning.isEmpty && !captureNewWord)) return null
        return editorTarget(connection, limit = 80, afterLimit = 80, allowSelection = allowSelection)
    }

    private fun trackLearningEdit(
        target: EditorTarget?, inserted: String, deleteBefore: Int = 0, deleteAfter: Int = 0, manual: Boolean = false,
    ) {
        if (target == null || !settings.learnWords || !learningAllowed || wordLearning.isEmpty) return
        val after = target.after ?: return
        val start = (target.cursor ?: minOf(selStart, selEnd)) - deleteBefore
        if (start < 0 || target.before.length < deleteBefore || after.length < deleteAfter) return
        if (start == 0 && target.before.isEmpty() && target.selected.isEmpty() && after.isEmpty()) {
            wordLearning.clear()
            return
        }
        val before = target.before.dropLast(deleteBefore)
        val removed = target.before.takeLast(deleteBefore) + target.selected + after.take(deleteAfter)
        wordLearning.edited(start, before, removed, after.drop(deleteAfter), inserted, manual)
    }

    private fun isWordElement(char: Char): Boolean = isWordChar(char) || char.isDigit()

    private fun isStandalonePronoun(target: EditorTarget): Boolean =
        suggestionsAllowed && layoutLanguage() == "en" && target.before.endsWith('i') &&
            target.before.getOrNull(target.before.length - 2)?.let(::isWordElement) != true &&
            target.after?.firstOrNull()?.let(::isWordElement) != true

    private fun capitalizeTypedPronoun(separator: String): Boolean {
        if (!suggestionsAllowed || layoutLanguage() != "en") return false
        val connection = currentInputConnection ?: return false
        if (connection.getTextBeforeCursor(1, 0)?.toString() != "i") return false
        val target = editorTarget(connection, limit = 2, afterLimit = 1) ?: return false
        return isStandalonePronoun(target) && commitCapitalizedPronoun(traceConnection(connection, "capitalize_i"), target, separator)
    }

    private fun commitCapitalizedPronoun(connection: InputConnection, target: EditorTarget, suffix: String): Boolean {
        val cursor = target.cursor
        if (Build.VERSION.SDK_INT >= 34 && cursor != null && cursor > 0 &&
            connection.replaceText(cursor - 1, cursor, "I$suffix", 1, null)) return true
        connection.beginBatchEdit()
        try {
            return connection.deleteSurroundingText(1, 0) && connection.commitText("I$suffix", 1)
        } finally {
            connection.endBatchEdit()
        }
    }

    private fun capitalizePronoun(word: String): String =
        if (word == "i" && suggestionsAllowed && layoutLanguage() == "en") "I" else word

    private data class Replacement(
        val connection: InputConnection,
        val editor: EditorTarget,
        val cursor: Int,
        val span: WordReplacement.Span,
        val language: String,
    ) {
        val start get() = cursor - span.left
        val end get() = cursor + span.right
    }

    private fun clearReplacementSession() {
        recentSwipes.clear()
        if (replacement != null) root?.toolbar?.cancelSuggestionPress()
        replacement = null
        revisitWordEnd = -1
    }

    private fun dismissWordReplacement() {
        revisitWordEnd = -1
        if (replacement == null) return
        cancelAiPredictions()
        clearStrip()
    }

    private fun showWordReplacement(): Boolean {
        val connection = currentInputConnection ?: return false
        val editor = editorTarget(connection, afterLimit = 64) ?: return false
        val after = editor.after ?: return false
        val cursor = editor.cursor ?: selEnd
        if (cursor < 0 || cursor != selEnd) return false
        val includeWordEnd = revisitWordEnd == cursor && (after.isNotEmpty() || replacement?.end == cursor)
        val span = WordReplacement.atCursor(editor.before, after, includeWordEnd)
            ?: return false
        val target = Replacement(connection, editor, cursor, span, MyWords.languageOf(span.word))
        if (target.start < 0) return false
        if (replacement == target) return true

        root?.toolbar?.cancelSuggestionPress()
        cancelAiPredictions()
        lastSwipe = null
        val beforeWord = editor.before.dropLast(span.left)
        val beforeTail = beforeWord.takeLast(24)
        val recent = recentSwipes.lastOrNull {
            it.word == span.word && it.before == beforeTail && (it.offset == null || it.offset == target.start)
        }
        val originals = recent?.alternatives.orEmpty().filterNot { it == span.word }
        if (originals.isNotEmpty()) {
            showReplacementOptions(target, originals)
            return true
        }

        ensureDictionary(target.language)
        val suggester = spellingSuggester(target.language)
        val corrections = suggester?.corrections(span.word, allowCompletion = false).orEmpty()
        val options = corrections.ifEmpty { suggester?.suggest(span.word, 12)?.suggestions.orEmpty() }
        showReplacementOptions(target, options)
        if (options.size > 1 && QwenModel.selectedState.ready) {
            val leftContext = SentenceContext.capture(beforeWord, target.start).let { it.context + it.prefix }
            val nextWord = after.drop(span.right).trimStart(' ', '\t').takeWhile(PredictionContext::isWordChar)
            val phrases = if (nextWord.isEmpty()) options else options.map { "$it $nextWord" }
            LocalQwen.rank(leftContext, phrases) { result ->
                val scores = result.getOrNull() ?: return@rank
                if (replacement != target || !replacementStillCurrent(target) ||
                    root?.toolbar?.suggestionTouchActive == true || scores.size != options.size) return@rank
                showReplacementOptions(target, options.indices.sortedByDescending { scores[it] }.map { options[it] })
            }
        }
        return true
    }

    private fun showReplacementOptions(target: Replacement, options: List<String>) {
        currentWord = ""
        val best = options.firstOrNull()
        if (best == null) clearStrip()
        else showStrip(listOf(options.getOrElse(1) { "" }, best, options.getOrElse(2) { "" }), 1, "replacement")
        replacement = target
    }

    private fun replacementStillCurrent(target: Replacement): Boolean =
        localAllowed() && selEnd == target.cursor && currentInputConnection === target.connection &&
            editorTarget(target.connection, afterLimit = 64) == target.editor

    private fun replaceWord(target: Replacement, word: String, traceId: Int?) {
        dismissWordReplacement()
        if (!replacementStillCurrent(target)) {
            typingTrace()?.event("suggestion_discarded") { put("id", traceId); put("reason", "editor_changed") }
            updateSuggestions()
            return
        }
        suggestionSpace = null
        lastAutoCorrect = null
        val connection = traceConnection(target.connection, "replace_word", traceId)
        if (Build.VERSION.SDK_INT >= 34 && target.editor.cursor != null &&
            connection.replaceText(target.start, target.end, word, 1, null)) {
            learnReplacement(target, word)
            return
        }

        // Some editors defer selection changes until the batch ends. Edit around the validated caret.
        connection.beginBatchEdit()
        val committed = try {
            connection.finishComposingText() &&
                connection.deleteSurroundingText(target.span.left, target.span.right) && connection.commitText(word, 1)
        } finally {
            connection.endBatchEdit()
        }
        if (committed) learnReplacement(target, word)
    }

    private fun learnReplacement(target: Replacement, word: String) {
        trackLearningEdit(target.editor, word, deleteBefore = target.span.left, deleteAfter = target.span.right)
        wordLearning.confirm(target.start, word, 2, target.editor.before.dropLast(target.span.left))
    }

    private fun swipeContext(before: String, cursor: Int): String {
        val text = if (before.lastOrNull()?.isWhitespace() == false)
            SentenceContext.capture("$before ", cursor + 1) else SentenceContext.capture(before, cursor)
        return if (emailField) EmailHelper.hint(layoutLanguage()) + text.context else text.context
    }

    private fun recognizeNextSwipe(preparation: PreparedSwipe? = null) {
        val swipe = pendingSwipes.first()
        val candidates = swipe.candidates
        val connection = currentInputConnection
        val target = connection?.let { glideTarget(it) }
        if (connection == null || target == null || !glideAllowed()) {
            cancelAiPredictions()
            updateSuggestions()
            return
        }
        val capitalizeBefore = isStandalonePronoun(target)
        val before = if (capitalizeBefore) target.before.dropLast(1) + "I" else target.before
        val context = swipeContext(before, target.cursor ?: selEnd)
        val preparedTicket = preparation?.takeIf { it.connection === connection && it.target == target }?.ticket
        val round = localRound
        val casing = shift
        val trace = typingTrace()
        val started = if (trace != null) SystemClock.elapsedRealtime() else 0L
        trace?.event("glide_ranking") {
            put("gestureId", swipe.traceId)
            put("context", context)
            put("selectedText", target.selected)
            put("prepared", preparedTicket != null)
        }
        var rankTiming: LocalQwen.RankTiming? = null
        val onTiming: ((LocalQwen.RankTiming) -> Unit)? = if (trace != null) ({ rankTiming = it }) else null
        LocalQwen.rank(context, candidates.map { it.word }, preparedTicket, onTiming) { result ->
            if (round != localRound) return@rank
            if (currentInputConnection !== connection || !glideAllowed() || glideTarget(connection) != target) {
                cancelAiPredictions()
                updateSuggestions()
                return@rank
            }
            pendingSwipes.removeFirst()
            // How you begin or go on with a message says nothing about a name in an email box.
            val message = before.takeUnless { emailField }
            val ranked = result.getOrNull()?.let { GlideRanking.rank(candidates, it, personalWords(), message) }.orEmpty()
            trace?.event("glide_ranked") {
                put("gestureId", swipe.traceId)
                put("elapsedMs", SystemClock.elapsedRealtime() - started)
                rankTiming?.let {
                    put("workerWaitMs", it.workerWaitMs)
                    put("modelLoadMs", it.modelLoadMs)
                    put("contextMs", it.contextMs)
                    put("scoringMs", it.scoringMs)
                    put("callbackWaitMs", it.callbackWaitMs)
                }
                put("modelScores", result.getOrNull()?.let { scores ->
                    scoredWords(candidates.zip(scores.asList()) { candidate, score -> ScoredWord(candidate.word, score) })
                })
                put("ranked", JSONArray(ranked))
                put("error", result.exceptionOrNull()?.javaClass?.simpleName)
            }
            if (ranked.isEmpty()) {
                when {
                    swipePending -> recognizeNextSwipe()
                    result.isFailure -> showModelNote("Model unavailable")
                    else -> updateSuggestions()
                }
                return@rank
            }
            fun cased(word: String) = when (casing) {
                ShiftState.LOCKED -> word.uppercase()
                ShiftState.ON -> word.replaceFirstChar { it.uppercaseChar() }
                ShiftState.OFF -> capitalizePronoun(word)
            }
            val words = if (emailField) ranked.map(EmailHelper::plain) else ranked
            val alternatives = words.map(::cased).distinct()
            val word = alternatives.first()
            // The swipe also finishes a word that was typed right before it.
            val typed = if (lastSwipe == null) PredictionContext.prefix(before) else ""
            acceptSwipe()
            lastAutoCorrect = null
            val last = before.lastOrNull()
            val space = if (target.selected.isEmpty() && last != null && (last.isLetterOrDigit() || last in ".,!?:;") &&
                !sameAddress(last, word.first())) " " else ""
            suggestionSpace = null
            val insert = space + word
            val observed = traceConnection(connection, "glide", swipe.traceId)
            val committed = if (capitalizeBefore) commitCapitalizedPronoun(observed, target, insert)
                else observed.commitText(insert, 1)
            trace?.event("glide_result") {
                put("gestureId", swipe.traceId)
                put("word", word)
                put("alternatives", JSONArray(alternatives.drop(1)))
                put("acceptedByEditor", committed)
            }
            if (!committed) {
                cancelAiPredictions()
                updateSuggestions()
                return@rank
            }
            if (capitalizeBefore) trackLearningEdit(target, "I$insert", deleteBefore = 1)
            else trackLearningEdit(target, insert)
            if (typed.isNotEmpty() && space.isNotEmpty())
                learnAccepted(typed, (target.cursor ?: selEnd) - typed.length, before = before.dropLast(typed.length).takeLast(80))
            if (shift == ShiftState.ON) setShift(ShiftState.OFF)
            lastSwipe = SwipeCommit(word, alternatives, target.cursor?.plus(insert.length), (before + space).takeLast(80), swipe.path)
            if (suggestionsAllowed) {
                if (recentSwipes.size == 32) recentSwipes.removeFirst()
                recentSwipes.addLast(RecentSwipe(word, (before + space).takeLast(24),
                    target.cursor?.plus(space.length), alternatives))
            }
            lastSpaceTime = 0
            currentWord = ""
            if (swipePending) {
                // Read the updated editor so the next word is ranked with this word as context.
                updateAutoShift()
                recognizeNextSwipe()
            } else if (suggestionsAllowed) {
                showSwipeStrip(lastSwipe!!)
            } else {
                updateSuggestions()
            }
        }
    }

    // ------------------------------------------------ backspace word-swipe

    override fun onBackspaceSwipe(words: Int) {
        dismissOffers()
        suggestionSpace = null
        voice?.onTyping()
        if (swipePending) cancelAiPredictions()
        val ic = traceConnection(currentInputConnection ?: return, "swipe_delete")
        if (bsOrigin < 0) {
            if (selStart < 0 || selStart != selEnd) return
            bsOrigin = selStart
            bsText = ic.getTextBeforeCursor(2000, 0) ?: ""
        }
        val text = bsText ?: return
        var i = text.length
        repeat(words) {
            while (i > 0 && !isWordChar(text[i - 1]) && !text[i - 1].isDigit()) i--
            while (i > 0 && (isWordChar(text[i - 1]) || text[i - 1].isDigit())) i--
        }
        val start = bsOrigin - (text.length - i)
        ic.setSelection(start.coerceAtLeast(0), bsOrigin)
    }

    override fun onBackspaceSwipeEnd(apply: Boolean) {
        val ic = currentInputConnection?.let { traceConnection(it, "swipe_delete") }
        if (ic != null && bsOrigin >= 0) {
            if (apply) {
                val target = learningTarget(ic)
                if (ic.commitText("", 1)) trackLearningEdit(target, "")
            } else ic.setSelection(bsOrigin, bsOrigin)
        }
        bsOrigin = -1
        bsText = null
        lastSwipe = null
        lastAutoCorrect = null
        updateSuggestions()
    }

    // ------------------------------------------------------------ toolbar

    override fun onSuggestion(index: Int) {
        val trace = typingTrace()
        val traceId = trace?.nextId()
        trace?.event("suggestion_tapped") {
            put("id", traceId)
            put("source", trace.suggestionSource())
            put("index", index)
            put("word", slotWords.getOrNull(index))
            put("replacing", replacement?.span?.word ?: lastSwipe?.word ?: currentWord)
        }
        if (modelNote) { if (modelNoteAction) openApp(MainActivity.OPEN_GEMMA); return }
        sprinkle?.let { sp ->
            if (index == 1 && sp.newText != null) undoSprinkle()
            return
        }
        val word = slotWords.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: return
        dismissOffers()
        replacement?.let { target ->
            replaceWord(target, word, traceId)
            return
        }
        val ic = traceConnection(currentInputConnection ?: return, "suggestion", traceId)
        if (stripBefore == null || selStart != selEnd || stripCursor != selEnd ||
            ic.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString() != stripBefore) {
            trace?.event("suggestion_discarded") { put("id", traceId); put("reason", "editor_changed") }
            updateSuggestions()
            return
        }
        cancelAiPredictions()
        suggestionSpace = null
        PredictionStats.count("accepted")
        lastAutoCorrect = null
        emailChips.getOrNull(index)?.let { chip ->
            ic.beginBatchEdit()
            if (chip.replace.isNotEmpty()) ic.deleteSurroundingText(chip.replace.length, 0)
            ic.commitText(chip.text, 1)
            ic.endBatchEdit()
            return
        }
        if (index == emojiSlot) {
            // Keeps the word and adds the emoji after it: "pizza 🍕 "
            val target = learningTarget(ic, captureNewWord = true)
            val afterWord = stripBefore?.lastOrNull()?.isWhitespace() == false
            if (afterWord) finishWord("", target)
            val inserted = if (afterWord) " $word" else word
            if (commitSpacedSuggestion(ic, inserted)) trackLearningEdit(target, "$inserted ")
            Prefs.addRecentEmoji(word)
            currentWord = ""
            updateSuggestions()
            return
        }
        if (word in PredictedPunctuation.marks) {
            commitPunctuationSuggestion(ic, word)
            return
        }
        val ls = lastSwipe
        val target = learningTarget(ic, captureNewWord = true)
        if (ls != null && emailField && word != ls.word && swipeWordBeforeCursor()) {
            // An address can go on right after it: no space, and it's still the word you swiped.
            ic.beginBatchEdit()
            if (ic.deleteSurroundingText(ls.word.length, 0) && ic.commitText(word, 1))
                lastSwipe = ls.copy(word = word, cursor = ls.cursor?.plus(word.length - ls.word.length))
            ic.endBatchEdit()
            updateSuggestions()
            return
        }
        if (ls != null && swipeWordBeforeCursor()) {
            // A tap accepts the word and advances the strip to next-word predictions.
            ic.beginBatchEdit()
            lastSwipe = null
            val committed = ic.deleteSurroundingText(ls.word.length, 0) && commitSpacedSuggestion(ic, word, ls.word.length)
            ic.endBatchEdit()
            if (committed) {
                learnSpacedSuggestion(target, word, ls.word.length)
                learnFinger(ls, word)
            }
            currentWord = ""
            updateSuggestions()
            return
        }
        val w = currentWord
        ic.beginBatchEdit()
        val committed = (w.isEmpty() || ic.deleteSurroundingText(w.length, 0)) && commitSpacedSuggestion(ic, word, w.length)
        ic.endBatchEdit()
        // Picking exactly what you typed teaches Yboard that word right away.
        if (committed) learnSpacedSuggestion(target, word, w.length)
        currentWord = ""
        if (shift == ShiftState.ON) setShift(ShiftState.OFF)
        updateSuggestions()
    }

    private fun learnSpacedSuggestion(target: EditorTarget?, word: String, replacedLength: Int) {
        val accepted = capitalizePronoun(word)
        trackLearningEdit(target, "$accepted ", deleteBefore = replacedLength)
        learnAccepted(accepted, (target?.cursor ?: selEnd) - replacedLength, 2, target?.before?.dropLast(replacedLength))
    }

    private fun commitSpacedSuggestion(ic: InputConnection, word: String, replacedLength: Int = 0): Boolean {
        val inserted = "${capitalizePronoun(word)} "
        val start = selEnd - replacedLength
        val committed = ic.commitText(inserted, 1)
        if (committed && start >= 0) {
            suggestionSpace = SuggestionSpace(start + inserted.length, inserted)
        }
        lastSpaceTime = 0
        return committed
    }

    private fun commitPunctuationSuggestion(ic: InputConnection, mark: String) {
        val target = editorTarget(ic, limit = 80, afterLimit = 80)
        if (target == null || (target.cursor != null && target.cursor != selEnd) ||
            !PredictedPunctuation.followsWord(target.before) ||
            !PredictedPunctuation.canInsertBefore(target.after?.firstOrNull())) {
            updateSuggestions()
            return
        }
        val inserted = "$mark "
        ic.beginBatchEdit()
        try {
            if (ic.deleteSurroundingText(1, 0)) {
                if (ic.commitText(inserted, 1)) trackLearningEdit(target, inserted, deleteBefore = 1)
                else ic.commitText(" ", 1)
            }
        } finally {
            ic.endBatchEdit()
        }
        lastSpaceTime = 0
        updateAutoShift()
        updateSuggestions()
    }

    private fun replaceSuggestionSpace(ic: InputConnection, punctuation: String): Boolean {
        val space = suggestionSpace ?: return false
        suggestionSpace = null
        if (punctuation !in PUNCTUATION) return false
        val target = editorTarget(ic, space.inserted.length) ?: return false
        if ((target.cursor != null && target.cursor != space.cursor) || !target.before.endsWith(space.inserted)) return false
        ic.beginBatchEdit()
        try {
            if (!ic.deleteSurroundingText(1, 0)) return false
            ic.commitText(punctuation, 1)
            return true
        } finally {
            ic.endBatchEdit()
        }
    }

    override fun onSuggestionLongPress(index: Int) {
        if (replacement != null) return
        if (sprinkle != null) return
        val word = slotWords.getOrNull(index)?.takeIf { it.isNotEmpty() } ?: return
        if (word in PredictedPunctuation.marks) return
        typingTrace()?.event("suggestion_long_pressed") { put("index", index); put("word", word) }
        val norm = Dictionary.normalize(word)
        val inDict = dictionaries[layoutLanguage()]?.contains(norm) == true
        if (userWords().isMine(norm)) {
            tell("“$word” is in My words. Remove it in Yboard → Words → My words")
            return
        }
        if (!inDict && userWords().count(norm) > 0) {
            userWords().forget(norm)
            tell("“$word” removed from learned words")
            updateSuggestions()
        }
    }

    override fun onToolbar(action: ToolbarShortcut) {
        val r = root ?: return
        dismissClipboardOffer()
        if (swipePending) cancelAiPredictions()
        if (action == ToolbarShortcut.MIC) {
            toggleVoice()
            return
        }
        voice?.onTyping()
        if (r.toolbar.active == action) {
            r.closePanel()
            return
        }
        when (action) {
            ToolbarShortcut.MENU -> openApp()
            ToolbarShortcut.UNDO -> {
                r.closePanel()
                sendKey(KeyEvent.KEYCODE_Z, false, ctrl = true)
            }
            ToolbarShortcut.CLIPBOARD -> openClipboard()
            ToolbarShortcut.THEMES -> openThemes()
            ToolbarShortcut.EDIT -> openEditing()
            ToolbarShortcut.SPRINKLE -> { r.closePanel(); sprinkleEmojis() }
            ToolbarShortcut.EMOJI -> openEmoji()
            ToolbarShortcut.STICKER -> stickers.openStickers("")
            ToolbarShortcut.MIC -> Unit
        }
    }

    /** Opens the app, on [screen] and with a [message] that says why. */
    private fun openApp(screen: String? = null, message: String? = null) {
        val intent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (screen != null) intent.putExtra(MainActivity.EXTRA_OPEN, screen)
        if (message != null) intent.putExtra(MainActivity.EXTRA_MESSAGE, message)
        startActivity(intent)
        requestHideSelf(0)
    }

    // ------------------------------------------------------------ stickers

    private val stickerHost = object : StickerScreens.Host {
        override val root get() = this@YboardIME.root
        override val settings get() = this@YboardIME.settings
        override val takesStickers get() = editorInfo?.let { StickerShare.mimeTypeFor(it) } != null
        override fun messageText(): String {
            if (isPasswordField(editorInfo)) return ""
            val ic = currentInputConnection ?: return ""
            boxTarget(ic)?.let { return it.second }
            val selected = ic.getSelectedText(0)
            if (!selected.isNullOrBlank()) return selected.toString()
            return "${ic.getTextBeforeCursor(1501, 0) ?: ""}${ic.getTextAfterCursor(1501, 0) ?: ""}"
        }
        override fun send(file: File) = StickerShare.send(this@YboardIME, currentInputConnection, editorInfo, file)
        override fun showPanel(panel: View) {
            closeBar()
            root?.showPanel(panel, ToolbarShortcut.STICKER.takeIf { it !in settings.toolbarShortcuts.hidden })
            clearStrip()
        }
        override fun openBar(bar: TypeBar) = this@YboardIME.openBar(bar)
        override fun closeScreens() {
            this@YboardIME.closeScreens()
            updateSuggestions()
        }
        override fun openEmoji() = this@YboardIME.openEmoji()
        override fun backspace() = handleBackspace()
        override fun tell(message: String) = this@YboardIME.tell(message)
    }

    // ------------------------------------------------------ ✨ emoji sprinkle

    /** A sprinkle on its way ([newText] null) or just done (the strip offers Undo). */
    private class Sprinkle(val start: Int, val oldText: String, var newText: String? = null)
    private var sprinkle: Sprinkle? = null
    private var sprinkleRound = 0

    /** The text to change: what's selected, else the whole box. (Absolute start, text) or null. */
    private fun boxTarget(ic: InputConnection): Pair<Int, String>? {
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val full = et.text?.toString() ?: return null
        val a = minOf(et.selectionStart, et.selectionEnd)
        val b = maxOf(et.selectionStart, et.selectionEnd)
        if (a >= 0 && b <= full.length && a < b) return et.startOffset + a to full.substring(a, b)
        return et.startOffset to full
    }

    /** Whether the box still has [text] at [start] (nothing was typed over it). */
    private fun stillThere(ic: InputConnection, start: Int, text: String): Boolean {
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return false
        val full = et.text?.toString() ?: return false
        val i = start - et.startOffset
        return i >= 0 && full.regionMatches(i, text, 0, text.length)
    }

    private fun replaceText(ic: InputConnection, start: Int, length: Int, text: String) {
        val observed = traceConnection(ic, "emoji_sprinkle")
        observed.beginBatchEdit()
        observed.setSelection(start, start + length)
        observed.commitText(text, 1)
        observed.endBatchEdit()
    }

    /** A short message, in the keyboard as long as that is open. */
    private fun tell(text: String) {
        val r = root
        if (r != null && isInputViewShown) r.showMessage(text) else Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    /** One message in the middle of the strip (a tap on it goes to [onSuggestion]). */
    private fun showNote(text: String) {
        slotWords = listOf("", text, "")
        slotDisplay = slotWords
        emojiSlot = -1
        typedSlot = -1
        emailChips = emptyList()
        root?.toolbar?.setSuggestions(slotWords, 1)
        traceStrip("emoji_sprinkle", slotWords, 1)
    }

    /** ✨: the AI adds fitting emojis to your message (or the words you selected). */
    private fun sprinkleEmojis() {
        val key = ApiKeyStore.get(this)
        if (key == null) { tell("Add your OpenAI key first: Yboard → OpenAI"); return }
        if (isPasswordField(editorInfo)) return
        val ic = currentInputConnection ?: return
        val target = boxTarget(ic)
        if (target == null) { tell("This app doesn't let the keyboard read its text"); return }
        val (start, text) = target
        if (text.isBlank()) { tell("Write your message first, then tap ✨"); return }
        if (text.length > 1500) { tell("That's long. Select the part to add emojis to."); return }
        val round = ++sprinkleRound
        val sp = Sprinkle(start, text)
        sprinkle = sp
        showNote("✨ Adding emojis…")
        aiExecutor.execute {
            val r = runCatching { OpenAi.sprinkle(key, text) }
            main.post {
                if (round != sprinkleRound || sprinkle !== sp) return@post
                val out = r.getOrNull()
                val c = currentInputConnection
                val merged = out?.let { EmojiText.sprinkleResult(text, it) }
                when {
                    out == null -> tell(OpenAi.friendly(r.exceptionOrNull() ?: Exception()))
                    c == null || !stillThere(c, start, text) -> tell("The text changed meanwhile. Tap ✨ again.")
                    merged == text -> tell("No emojis to add")
                    merged != null -> {
                        replaceText(c, start, text.length, merged)
                        sp.newText = merged
                        android.util.Log.i("YboardTyping", "sprinkle: added emojis")
                        showNote("↩ Undo emojis")
                        return@post
                    }
                }
                sprinkle = null
                updateSuggestions()
            }
        }
    }

    private fun undoSprinkle() {
        val sp = sprinkle ?: return
        val now = sp.newText ?: return
        sprinkle = null
        val ic = currentInputConnection ?: return
        if (stillThere(ic, sp.start, now)) replaceText(ic, sp.start, now.length, sp.oldText)
        updateSuggestions()
    }

    /** While a sprinkle is on its way or just done, the strip shows it. False = show the usual strip. */
    private fun sprinkleNote(): Boolean {
        val sp = sprinkle ?: return false
        val done = sp.newText
        if (done == null) { showNote("✨ Adding emojis…"); return true }
        val ic = currentInputConnection
        if (ic != null && selEnd <= sp.start + done.length && stillThere(ic, sp.start, done)) {
            showNote("↩ Undo emojis")
            return true
        }
        sprinkle = null
        return false
    }

    // ------------------------------------------------ names in both languages

    private val pairsAsked = HashSet<String>()

    /**
     * Words in "My words" that don't have their other-language spelling yet ("Yoav" ⇄ "יואב") get it from
     * the AI in the background, once, so voice typing can write a name in the language you're speaking.
     */
    private fun ensureNamePairs() {
        val s = settings
        val missing = s.myWords.filter { MyWords.pairOf(it, s.myWordPairs) == null && it !in pairsAsked }.take(40)
        if (missing.isEmpty()) return
        val key = ApiKeyStore.get(this) ?: return
        pairsAsked.addAll(missing)
        aiExecutor.execute {
            val found = runCatching { OpenAi.otherSpellings(key, missing, s.myWords) }.getOrDefault(emptyMap())
            android.util.Log.i("YboardVoice", "names: found ${found.size} of ${missing.size} spellings")
            if (found.isEmpty()) return@execute
            main.post {
                Prefs.update { st ->
                    var pairs = st.myWordPairs
                    found.forEach { (w, other) ->
                        if (MyWords.pairOf(w, pairs) == null) MyWords.withPair(pairs, w, other)?.let { pairs = it }
                    }
                    st.copy(myWordPairs = pairs)
                }
            }
        }
    }

    // ------------------------------------------------------- AI voice typing

    private val voiceInStrip: Boolean get() = voice?.showsStatus == true

    private val voiceHost = object : VoiceTyping.Host {
        override fun read() = currentInputConnection?.let { VoiceDraft.read(it, selStart, selEnd) }
        override fun put(edit: VoiceDraft.Edit, now: VoiceDraft) = putDictation(edit, now)
        override fun whenFree(action: () -> Unit) {
            // New words at the cursor would be the next ones you delete.
            val deleting = bsOrigin >= 0 || SystemClock.uptimeMillis() - lastDeletedAt < DELETING_PAUSE_MS
            if (isInputViewShown && (deleting || busyWithStrip)) main.postDelayed({ whenFree(action) }, 50) else action()
        }
        override fun onVoiceUi(status: String?, level: Float, seconds: Int?) {
            root?.apply {
                // Keep the display awake while you wait for the text too.
                keepScreenOn = status != null
                toolbar.setVoice(status, level, seconds)
                toolbar.voiceBusy = dictations.working.value
            }
        }
        override fun onEnded() {
            val waits = dictations.waiting.any { it.id == voice?.id }
            voice = null
            voiceBox = null
            onVoiceUi(null, 0f, null)
            if (waits) offerDictation() else showDictations()
            updateSuggestions()
        }
        override fun showMessage(text: String) = tell(text)
    }

    override fun onCancelRecording() {
        voice?.cancel()
    }

    private fun leaveVoice() {
        voice?.leave()
        voice = null
        voiceBox = null
    }

    /**
     * Whether [info] is still the box you dictated in, when the app starts it again. On a web page this can also be the
     * next box, which looks the same. Only the text in it can tell them apart.
     */
    private fun isVoiceBox(info: EditorInfo): Boolean {
        val box = voiceBox ?: return false
        if (info.packageName != box.packageName || info.fieldId != box.fieldId ||
            info.hintText?.toString() != box.hintText?.toString()) return false
        if (EditorPolicy.ownView(info.fieldId, info.inputType, info.hintText)) return true
        val text = voice?.draft?.text
        return !text.isNullOrBlank() && info.inputType == box.inputType &&
            currentInputConnection?.let { VoiceDraft.read(it, info.initialSelStart, info.initialSelEnd) }?.text == text
    }

    /** The keyboard closes: what you said still becomes text. */
    private fun finishDictation() {
        if (dictations.working.value) DictationService.start(this)
    }

    private fun onDictationChanged(id: Long, message: String?) {
        root?.toolbar?.voiceBusy = dictations.working.value
        when {
            id == voice?.id -> voice?.update(message)
            id == offeredDictation?.id -> showDictations()
            dictations.waiting.any { it.id == id } -> offerDictation()
        }
    }

    private val busyWithStrip get() = swipePending || root?.toolbar?.suggestionTouchActive == true

    /** Shows what waits, but not in place of the suggestions while you type. */
    private fun offerDictation() {
        main.removeCallbacks(offerDictationLater)
        if (!isInputViewShown) return
        val wait = lastTypedAt + TYPING_PAUSE_MS - SystemClock.uptimeMillis()
        if (wait > 0 || busyWithStrip) {
            main.postDelayed(offerDictationLater, wait.coerceAtLeast(100))
        } else {
            offersDictation = true
            showDictations()
        }
    }

    private fun showDictations() {
        val toolbar = root?.toolbar ?: return
        toolbar.voiceBusy = dictations.working.value
        val info = currentInputEditorInfo
        val dictation = if (offersDictation && info != null && canOffer(info) &&
            getSystemService(KeyguardManager::class.java)?.isDeviceLocked != true
        ) dictations.waiting.firstOrNull { it.id != voice?.id } else null
        if (dictation?.id != offeredDictation?.id) dictationOfferedAt = SystemClock.uptimeMillis()
        offeredDictation = dictation
        // An empty box gets a corrected text as a whole, so show that and not only what you said.
        val text = if (dictation?.revised == null) null
            else dictation.words ?: if (voiceHost.read()?.text?.isEmpty() == true) dictation.revised else dictation.transcript
        toolbar.setDictation(if (dictation == null) null else text?.let(::previewOf) ?: getString(R.string.retry_dictation), failed = text == null)
    }

    /** The one that a tap is meant for. Not one that took its place just now, such as after a double tap. */
    private fun tappedDictation() = offeredDictation?.takeIf { SystemClock.uptimeMillis() - dictationOfferedAt > 300 }

    override fun onDictation() {
        val dictation = tappedDictation() ?: return
        dismissClipboardOffer()
        val now = voiceHost.read()
        val words = dictation.words
        val done = if (now == null && words != null) {
            // Some boxes don't show their text, but they take more of it.
            currentInputConnection?.let { traceConnection(it, "voice").commitText(words, 1) } == true
        } else {
            val edit = now?.let(dictation::editIn) ?: return startVoice { it.write(dictation.id) }
            putDictation(edit, now)
        }
        if (!done) {
            tell("This box didn't take the text.")
            return
        }
        dictations.remove(dictation.id)
        lastSpaceTime = 0
        cancelAiPredictions()
        showDictations()
        updateAutoShift()
        updateSuggestions()
    }

    override fun onDictationDiscarded() {
        dictations.remove((tappedDictation() ?: return).id)
        showDictations()
    }

    private fun putDictation(edit: VoiceDraft.Edit, now: VoiceDraft): Boolean {
        val connection = traceConnection(currentInputConnection ?: return false, "voice")
        if (!connection.put(edit, now)) return false
        val change = edit.change
        // A box that is full or only takes numbers says yes too, but leaves the words out.
        if (change.insert.isNotEmpty() && voiceHost.read()?.text == now.text) return false
        // What you typed after it has moved.
        suggestionSpace = suggestionSpace?.let { it.copy(cursor = change.move(it.cursor)) }
        lastSwipe = lastSwipe?.let { it.copy(cursor = it.cursor?.let(change::move)) }
        recentSwipes.replaceAll { it.copy(offset = it.offset?.let(change::move)) }
        wordLearning.edited(change.start, now.text.substring(0, change.start), now.text.substring(change.start, change.end),
            now.text.substring(change.end), change.insert, manual = false)
        learnAccepted(now.wordsAfter(change), null)
        return true
    }

    private fun isPasswordField(info: EditorInfo?): Boolean {
        info ?: return false
        val variation = info.inputType and InputType.TYPE_MASK_VARIATION
        return when (info.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    private fun toggleVoice() {
        voice?.let {
            if (it.isRecording) it.stop() else tell("Yboard is still writing down what you said.")
            return
        }
        if (isPasswordField(editorInfo)) {
            tell("Voice typing is off in password fields")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED && ApiKeyStore.get(this) != null) {
            openApp(MainActivity.OPEN_VOICE, "Allow the microphone here to use voice typing")
            return
        }
        startVoice { it.start() }
    }

    private fun startVoice(action: (VoiceTyping) -> Unit) {
        if (ApiKeyStore.get(this) == null) {
            openApp(MainActivity.OPEN_OPENAI, "Add your OpenAI key here to use voice typing")
            return
        }
        leaveVoice()
        closeScreens()
        clearStrip()
        clearAutofill()
        suggestionSpace = null
        val session = VoiceTyping(dictations, voiceHost, (application as YboardApp).voiceServices)
        voice = session
        voiceBox = currentInputEditorInfo
        action(session)
    }

    private fun commitEmoji(e: String, source: String) {
        lastSwipe = null
        commitPanelText(e, source)
        if (e !in EmojiSearch.kaomoji(this)) Prefs.addRecentEmoji(e)
    }

    private fun openEmoji() {
        val r = root ?: return
        if (swipePending) cancelAiPredictions()
        val panel = EmojiPanel(
            this,
            onEmoji = { e -> commitEmoji(e, "emoji") },
            onBackspace = { handleBackspace() },
            onSpace = { handleSpace() },
            onClose = { r.closePanel() },
            onSearch = { openEmojiSearch() },
            onStickers = { stickers.openStickers("") },
        )
        r.showPanel(panel, ToolbarShortcut.EMOJI.takeIf { it !in r.settings.toolbarShortcuts.hidden })
        clearStrip()
        onceEmojiLoaded { panel.fill() }
    }

    /** Right after the keyboard starts, the list of emoji may still be on its way. */
    private fun onceEmojiLoaded(action: () -> Unit) {
        if (!EmojiSearch.isLoaded) thread { EmojiSearch.load(this); main.post(action) }
    }

    // ------------------------------------------------------- emoji search

    private fun openEmojiSearch() {
        val bar = EmojiSearchBar(
            this,
            onPick = { e -> commitEmoji(e, "emoji_search") },
            onBack = { closeBar(); openEmoji() },
        )
        openBar(bar)
        onceEmojiLoaded { bar.refresh() }
    }

    // ---------------------------------------------- a box of the keyboard's own

    /** Shows [bar] above the letters. They go into it until it is closed. */
    private fun openBar(bar: TypeBar) {
        val r = root ?: return
        r.closePanel()
        typeBar = bar
        r.showSearchBar(bar)
        mode = Mode.LETTERS
        setShift(ShiftState.OFF)
        refreshLayout()
        updateGesture()
        clearStrip()
    }

    private fun closeBar() {
        if (typeBar == null) return
        root?.hideSearchBar()
        typeBar = null
        updateGesture()
        updateSuggestions()
    }

    private fun closeScreens() {
        closeBar()
        root?.closePanel()
    }

    private fun typeInto(bar: TypeBar, key: KeyDef): Boolean {
        when (key.type) {
            KeyType.CHAR, KeyType.COMMA, KeyType.PERIOD -> {
                bar.type(key.output)
                if (shift == ShiftState.ON) setShift(ShiftState.OFF)
            }
            KeyType.SPACE -> bar.type(" ")
            KeyType.BACKSPACE -> bar.delete()
            KeyType.ENTER -> bar.enter()
            else -> return false
        }
        return true
    }

    // ------------------------------------------------------- other panels

    private fun openClipboard() {
        val r = root ?: return
        captureClip()
        val panel = ClipboardPanel(
            this,
            onPick = { text -> commitPanelText(text, "clipboard_history") },
            onDelete = { text -> clips.remove(text); Prefs.saveClips(clips); (r.panelView as? ClipboardPanel)?.setItems(clips) },
            onClear = { clips.clear(); Prefs.saveClips(clips); (r.panelView as? ClipboardPanel)?.setItems(clips) },
        )
        panel.setItems(clips)
        r.showPanel(panel, ToolbarShortcut.CLIPBOARD)
    }

    private fun openThemes() {
        val r = root ?: return
        r.showPanel(ThemesPanel(
            this,
            onPick = { theme -> Prefs.update { it.copy(theme = theme) } },
            onBgOpacity = { v -> Prefs.updateTheme { it.copy(bgOpacity = v) } },
            onKeyOpacity = { v -> Prefs.updateTheme { it.copy(keyOpacity = v) } },
            onMore = { openApp() },
        ), ToolbarShortcut.THEMES)
    }

    private fun openEditing() {
        val r = root ?: return
        val pad = GridPadView.editPanel(this)
        pad.toggled = if (selecting) setOf(GridPadView.SELECT) else emptySet()
        pad.onCell = { id -> onEditAction(id, pad) }
        r.showPanel(pad, ToolbarShortcut.EDIT)
    }

    private fun onEditAction(id: Int, pad: GridPadView) {
        val ic = traceConnection(currentInputConnection ?: return, "edit_panel")
        when (id) {
            GridPadView.UP -> sendKey(KeyEvent.KEYCODE_DPAD_UP, selecting)
            GridPadView.DOWN -> sendKey(KeyEvent.KEYCODE_DPAD_DOWN, selecting)
            GridPadView.LEFT -> sendKey(KeyEvent.KEYCODE_DPAD_LEFT, selecting)
            GridPadView.RIGHT -> sendKey(KeyEvent.KEYCODE_DPAD_RIGHT, selecting)
            GridPadView.HOME -> sendKey(KeyEvent.KEYCODE_MOVE_HOME, selecting)
            GridPadView.END -> sendKey(KeyEvent.KEYCODE_MOVE_END, selecting)
            GridPadView.SELECT -> {
                selecting = !selecting
                pad.toggled = if (selecting) setOf(GridPadView.SELECT) else emptySet()
            }
            GridPadView.SELECT_ALL -> ic.performContextMenuAction(android.R.id.selectAll)
            GridPadView.COPY -> ic.performContextMenuAction(android.R.id.copy)
            GridPadView.CUT -> ic.performContextMenuAction(android.R.id.cut)
            GridPadView.PASTE -> ic.performContextMenuAction(android.R.id.paste)
            GridPadView.BACKSPACE -> handleBackspace()
            GridPadView.UNDO -> sendKey(KeyEvent.KEYCODE_Z, false, ctrl = true)
            GridPadView.REDO -> sendKey(KeyEvent.KEYCODE_Z, true, ctrl = true)
        }
    }

    private fun sendKey(code: Int, shiftHeld: Boolean, ctrl: Boolean = false) {
        val ic = traceConnection(currentInputConnection ?: return, "edit_panel")
        var meta = 0
        if (shiftHeld) meta = meta or KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        if (ctrl) meta = meta or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val now = SystemClock.uptimeMillis()
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        ic.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, meta))
    }

    private fun offerClipboardText(info: EditorInfo) {
        val timestamp = if (canOffer(info)) clipboard?.primaryClipDescription?.timestamp else null
        if (timestamp == offeredClipTimestamp) return
        dismissClipboardOffer()
        if (timestamp == null) return
        val text = freshClipboardText(timestamp) ?: return
        val label = previewOf(text)
        offeredClipTimestamp = timestamp
        root?.toolbar?.setClipboardSuggestion(label)
        typingTrace()?.event("clipboard_suggestion_shown") { put("preview", label) }
        main.postDelayed(expireClipboardOffer, clipboardOfferTimeLeft(timestamp).coerceAtLeast(0L))
    }

    /** Whether a text can wait above the keys for this box. */
    private fun canOffer(info: EditorInfo): Boolean =
        settings.toolbar && info.inputType != InputType.TYPE_NULL && !isPasswordField(info)

    /** The beginning of [text] on one line. */
    private fun previewOf(text: String): String {
        val trimmed = text.trim()
        val preview = trimmed.take(PREVIEW_LIMIT).trimEnd(Char::isHighSurrogate).replace(PREVIEW_WHITESPACE, " ").trimEnd()
        return if (trimmed.length > PREVIEW_LIMIT) "$preview…" else preview
    }

    /** You type, so what waits above the keys makes room for suggestions until you open the keyboard again. */
    private fun dismissOffers() {
        lastTypedAt = SystemClock.uptimeMillis()
        dismissClipboardOffer()
        if (!offersDictation) return
        offersDictation = false
        showDictations()
    }

    private fun clipboardOfferTimeLeft(timestamp: Long): Long {
        val age = System.currentTimeMillis() - timestamp
        return if (timestamp > 0 && age >= 0) CLIPBOARD_OFFER_DURATION_MS - age else 0L
    }

    private fun freshClipboardText(timestamp: Long): String? {
        if (clipboardOfferTimeLeft(timestamp) <= 0 || Prefs.pastedClipTimestamp == timestamp) return null
        val clip = clipboard?.primaryClip ?: return null
        val description = clip.description
        if (description.timestamp != timestamp ||
            description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true ||
            clip.itemCount == 0
        ) return null
        return clip.getItemAt(0).text?.toString()?.takeUnless { it.isBlank() || ApiKeyStore.looksLikeSecret(it) }
    }

    private fun dismissClipboardOffer() {
        if (offeredClipTimestamp == null) return
        offeredClipTimestamp = null
        main.removeCallbacks(expireClipboardOffer)
        root?.toolbar?.setClipboardSuggestion(null)
    }

    override fun onClipboardSuggestion() {
        val timestamp = offeredClipTimestamp ?: return
        dismissClipboardOffer()
        val ic = traceConnection(currentInputConnection ?: return, "clipboard_suggestion")
        val text = freshClipboardText(timestamp) ?: return
        if (!ic.commitText(text, 1)) return
        Prefs.pastedClipTimestamp = timestamp
        suggestionSpace = null
        lastAutoCorrect = null
        lastSwipe = null
        lastSpaceTime = 0
        cancelAiPredictions()
        updateAutoShift()
        updateSuggestions()
    }

    private fun commitPanelText(text: String, source: String) {
        val connection = currentInputConnection ?: return
        traceConnection(connection, source).commitText(text, 1)
    }

    private fun captureClip() {
        try {
            val clip = clipboard?.primaryClip ?: return
            val extras = clip.description?.extras
            if (extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true) return
            if (clip.itemCount == 0) return
            val text = clip.getItemAt(0)?.coerceToText(this)?.toString()?.trim()
            if (text.isNullOrEmpty()) return
            if (ApiKeyStore.looksLikeSecret(text)) return  // never keep API keys / tokens
            clips.remove(text)
            clips.add(0, text)
            while (clips.size > 25) clips.removeAt(clips.size - 1)
            Prefs.saveClips(clips)
            (root?.panelView as? ClipboardPanel)?.setItems(clips)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val CLIPBOARD_OFFER_DURATION_MS = 120_000L
        private const val PREVIEW_LIMIT = 160
        private val PREVIEW_WHITESPACE = Regex("[\\s\\p{Z}]+")
        /** As long without a key as this, and a text that got ready can take the place of the suggestions. */
        private const val TYPING_PAUSE_MS = 2_000L
        private const val DELETING_PAUSE_MS = 1_000L

        /** Typing one of these right after a word finishes the word (and may autocorrect it). */
        private val LEARNED_TOKEN = Regex("[\\p{L}\\p{M}'’׳״]+")
        private val PUNCTUATION = setOf(".", ",", "!", "?", ";", ":")
    }
}
