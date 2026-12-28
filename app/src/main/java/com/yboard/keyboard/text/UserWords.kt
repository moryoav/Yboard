package com.yboard.keyboard.text

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import com.yboard.keyboard.settings.replaceTexts
import com.yboard.keyboard.settings.texts
import org.json.JSONObject
import java.text.Collator
import java.util.Locale

/**
 * Words Yboard learns from you (names, slang, words missing from the dictionary), how often you use
 * dictionary words and what usually follows them, so suggestions get more personal over time.
 * Stored only on the phone.
 */
class UserWords private constructor(
    private val sp: SharedPreferences?, private val nextSp: SharedPreferences?, private val language: String,
) {

    data class LearnedWord(val normalized: String, val spelling: String)

    private class Entry(var spelling: String, var count: Int)

    private val words = HashMap<String, Entry>()
    private var revision = 0L
    val cacheRevision: Long get() = revision + mineRevision
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var savePending = false
    internal val next by lazy { NextWords(nextSp?.getString(language, null)) }

    /** The built-in words of this language, once they are loaded. */
    internal var dictionary: Dictionary? = null

    init { load() }

    private fun load() {
        words.clear()
        try {
            val raw = sp?.getString(language, null)
            if (raw != null) {
                val o = JSONObject(raw)
                o.keys().forEach { norm ->
                    val e = o.optJSONArray(norm) ?: return@forEach
                    words[norm] = Entry(e.optString(0, norm), e.optInt(1, 1))
                }
            }
        } catch (_: Exception) {
        }
    }

    /** "My words" in this language: normalized -> how you spell it. */
    private fun mine(): Map<String, String> = myWords[language].orEmpty()

    /** You added this word yourself (Yboard → Words → My words). */
    fun isMine(norm: String): Boolean = norm in mine()

    fun count(norm: String): Int = maxOf(words[norm]?.count ?: 0, if (norm in mine()) MINE_COUNT else 0)

    /** A word counts as "known" once you've typed it twice (or picked it from the strip), or added it. */
    fun isKnown(norm: String): Boolean = count(norm) >= KNOWN_AT

    fun spelling(norm: String): String? = mine()[norm] ?: words[norm]?.spelling

    /** Reads what followed each word before it is needed, off the input thread. */
    internal fun warmUp() { next }

    /** All the uses that [count] is a part of. */
    internal fun uses(): Int = words.values.sumOf { it.count } + MINE_COUNT * mine().size

    fun learn(word: String, amount: Int = 1, before: String? = null) {
        record(word, amount, before)
    }

    /**
     * Counts [word], and that it followed the last word of [before] when that text is known.
     * Returns a one-use reversal for what this occurrence actually added.
     */
    internal fun record(word: String, amount: Int, before: String? = null): (() -> Unit)? {
        if (before?.lastOrNull()?.isLetterOrDigit() == true) return null  // the end of "4th" is not a word
        val undoNext = before?.let { next.record(it, word) }
        val undoUse = recordUse(word, amount)
        if (undoNext == null && undoUse == null) return null
        scheduleSave()
        return {
            undoNext?.invoke()
            undoUse?.invoke()
            scheduleSave()
        }
    }

    private fun recordUse(word: String, amount: Int): (() -> Unit)? {
        val clean = word.trim()
        if (clean.length !in 2..32 || clean.any { it.isDigit() || it.isWhitespace() }) return null
        val norm = Dictionary.normalize(clean)
        val e = words.getOrPut(norm) { Entry(clean, 0) }
        val added = minOf(amount, 9999 - e.count)
        e.count += added
        e.spelling = clean
        revision++
        if (words.size > MAX_WORDS) trim()
        var remaining = added
        return {
            if (remaining > 0 && words[norm] === e) {
                e.count -= remaining
                remaining = 0
                if (e.count <= 0) words.remove(norm)
                revision++
            }
        }
    }

    fun learnedWords(): List<LearnedWord> {
        val collator = Collator.getInstance(Locale.forLanguageTag(language))
        return words.map { (norm, entry) -> LearnedWord(norm, entry.spelling) }
            .sortedWith { first, second -> collator.compare(first.spelling, second.spelling) }
    }

    fun forget(norm: String) {
        if (words.remove(norm) == null) return
        next.forget(norm)
        revision++
        save()
    }

    fun clear() {
        words.clear()
        next.clear()
        revision++
        scheduleSave()
    }

    /** Known learned words starting with [c], as dictionary-style entries. */
    fun knownStartingWith(c: Char): List<WordFreq> =
        known { it.firstOrNull() == c }.sortedByDescending { it.freq }

    /**
     * Dictionary words also gain a personal prior. Any word you wrote once can be swiped,
     * and rare abbreviations from the dictionary only then.
     */
    fun swipeCandidates(base: List<WordFreq>, c: Char, personalized: Boolean): List<WordFreq> {
        val listed = base.filterNot { it.isRareAbbreviation && count(Dictionary.normalize(it.word)) == 0 }
        if (!personalized) return listed
        val combined = listed.associateBy { Dictionary.normalize(it.word) }.toMutableMap()
        known(uses = 1) { it.firstOrNull() == c }.sortedByDescending { it.freq }.forEach { wf -> combined.putIfAbsent(Dictionary.normalize(wf.word), wf) }
        return combined.values.map { wf ->
            val uses = count(Dictionary.normalize(wf.word))
            wf.copy(freq = (wf.freq + 8 * uses.coerceAtMost(18)).coerceAtMost(255))
        }.sortedByDescending { it.freq }
    }

    fun knownWithPrefix(prefix: String): List<WordFreq> = known { it.startsWith(prefix) }

    /** Words you used at least [uses] times, plus your own words, whose normalized form passes [filter]. */
    private fun known(uses: Int = KNOWN_AT, filter: (String) -> Boolean): List<WordFreq> {
        val out = HashMap<String, WordFreq>()
        words.forEach { (norm, e) ->
            if (e.count >= uses && filter(norm)) out[norm] = WordFreq(e.spelling, learnedFreq(e.count))
        }
        mine().forEach { (norm, spelling) ->
            if (filter(norm)) out[norm] = WordFreq(spelling, learnedFreq(count(norm)))
        }
        return out.values.toList()
    }

    /**
     * Makes room by forgetting the words you use least. The dictionary still knows an ordinary word,
     * so it goes before your own ones, unless you use it often.
     */
    private fun trim() {
        val drop = words.entries.sortedBy { (norm, entry) ->
            entry.count + if (dictionary?.isOrdinary(norm) == true) 0 else OWN_WORD_COUNT
        }.take(words.size - MAX_WORDS + 200)
        drop.forEach { words.remove(it.key) }
    }

    private fun scheduleSave() {
        if (savePending || sp == null) return
        savePending = true
        handler.postDelayed({
            savePending = false
            save()
        }, 3000L)
    }

    private fun save() {
        val prefs = sp ?: return
        val o = JSONObject()
        words.forEach { (norm, e) -> o.put(norm, org.json.JSONArray().put(e.spelling).put(e.count)) }
        prefs.edit().putString(language, o.toString()).apply()
        nextSp?.edit()?.putString(language, next.snapshot())?.apply()
    }

    companion object {
        private const val KNOWN_AT = 2
        /** Your own words rank like a word you've used a dozen times. */
        private const val MINE_COUNT = 12
        private const val MAX_WORDS = 3000
        /** When the memory is full, a word of your own counts as if you had used it this many times more. */
        private const val OWN_WORD_COUNT = 4
        private const val WORDS_FILE = "yboard_words"
        private const val NEXT_FILE = "yboard_next"
        private val cache = HashMap<String, UserWords>()

        /** "My words" by language ("en" / "he"): normalized -> spelling. */
        @Volatile private var myWords: Map<String, Map<String, String>> = emptyMap()
        @Volatile private var mineRevision = 0L

        /** Sets "My words" (from settings). Each word goes to its language by its letters. */
        fun setMyWords(list: List<String>) {
            val next = list.groupBy { MyWords.languageOf(it) }
                .mapValues { (_, ws) -> ws.associateBy { Dictionary.normalize(it) } }
            if (next != myWords) { myWords = next; mineRevision++ }
        }

        fun learnedFreq(count: Int): Int = (110 + count * 15).coerceAtMost(240)

        fun get(context: Context, language: String): UserWords = synchronized(cache) {
            cache.getOrPut(language) { UserWords(file(context, WORDS_FILE), file(context, NEXT_FILE), language) }
        }

        /** In-memory only (tests). */
        fun inMemory(language: String) = UserWords(null, null, language)

        /** What is stored by language: the words, and what follows them. */
        fun export(context: Context): Pair<Map<String, String>, Map<String, String>> {
            synchronized(cache) { cache.values.forEach { it.save() } }
            return file(context, WORDS_FILE).texts() to file(context, NEXT_FILE).texts()
        }

        /** Replaces everything learned. The keyboard goes on with the same objects, so none of them saves the old words again. */
        fun restore(context: Context, words: Map<String, String>, next: Map<String, String>) = synchronized(cache) {
            file(context, WORDS_FILE).replaceTexts(words)
            file(context, NEXT_FILE).replaceTexts(next)
            cache.forEach { (language, stored) ->
                stored.load()
                stored.next.load(next[language])
                stored.revision++
            }
        }

        fun clearAll(context: Context) {
            synchronized(cache) { cache.values.forEach { it.clear() } }
            listOf(WORDS_FILE, NEXT_FILE).forEach { file(context, it).edit().clear().apply() }
            FingerMap.clearAll(context)
        }

        private fun file(context: Context, name: String) =
            context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    }
}
