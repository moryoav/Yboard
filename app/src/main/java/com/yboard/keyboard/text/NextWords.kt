package com.yboard.keyboard.text

import org.json.JSONObject

/**
 * What you usually write after each word: the previous word, or [START] at the start of a sentence, leads to
 * the words that followed it and how often. One word back is enough, because the model knows common phrases.
 * [UserWords] owns it, so learning, forgetting and clearing always cover both.
 */
internal class NextWords(saved: String? = null) {
    /** [uses] counts every time, also when the word that followed is no longer among the [counts]. */
    class Followers(var uses: Int = 0) {
        val counts = LinkedHashMap<String, Int>()
    }

    // Least recently used first, here and in the counts.
    private val after = LinkedHashMap<String, Followers>()

    init { load(saved) }

    /** Takes over a [snapshot] in place of everything counted so far. */
    fun load(saved: String?) {
        after.clear()
        runCatching { if (saved?.startsWith("{") == true) readOldFormat(saved) else saved?.let(::read) }
    }

    /** What followed the last word of [before], the text up to the word being typed. */
    fun after(before: String): Followers? = after[previousWord(before)]

    /** Counts [word] after the last word of [before]. The returned reversal works once. */
    fun record(before: String, word: String): (() -> Unit)? {
        val next = plain(word) ?: return null
        val previous = previousWord(before)
        val followers = add(previous, next, 1)
        if (after.size > MAX_BEGINNINGS) trim()
        var reversed = false
        return {
            if (!reversed && after[previous] === followers) {
                reversed = true
                val left = (followers.counts[next] ?: 0) - 1
                if (left > 0) followers.counts[next] = left else followers.counts.remove(next)
                if (--followers.uses <= 0) after.remove(previous)
            }
        }
    }

    fun forget(word: String) {
        val key = plain(word) ?: return
        after.remove(key)
        after.values.removeAll { followers ->
            followers.uses -= followers.counts.remove(key) ?: 0
            followers.uses <= 0
        }
    }

    fun clear() = after.clear()

    private fun add(previous: String, next: String, amount: Int): Followers {
        val followers = after.remove(previous) ?: Followers()
        after[previous] = followers
        followers.uses += amount
        val count = (followers.counts.remove(next) ?: 0) + amount
        // Make room before adding, so a new word gets a chance to come up again.
        if (followers.counts.size == MAX_FOLLOWERS) followers.counts.remove(followers.counts.minBy { it.value }.key)
        followers.counts[next] = count
        return followers
    }

    private fun trim() {
        after.entries.sortedBy { it.value.uses }.take(after.size - MAX_BEGINNINGS + 200).forEach { after.remove(it.key) }
    }

    /** "previous uses word count word count|previous ...": only letters and apostrophes, so nothing needs escaping. */
    fun snapshot(): String = buildString {
        after.forEach { (previous, followers) ->
            if (isNotEmpty()) append('|')
            append(previous).append(' ').append(followers.uses)
            followers.counts.forEach { (word, count) -> append(' ').append(word).append(' ').append(count) }
        }
    }

    private fun read(saved: String) = saved.splitToSequence('|').forEach { line ->
        val fields = line.split(' ')
        val followers = Followers(fields.getOrNull(1)?.toIntOrNull() ?: return@forEach)
        for (i in 2 until fields.size - 1 step 2) followers.counts[fields[i]] = fields[i + 1].toInt()
        after[fields[0]] = followers
    }

    /** Versions before 1.9 kept up to four words back, without a total. */
    private fun readOldFormat(saved: String) {
        val old = JSONObject(saved)
        old.keys().asSequence().filter { ' ' !in it }.forEach { previous ->
            val words = old.optJSONArray(previous) ?: return@forEach
            for (i in 0 until words.length() - 1 step 2) {
                plain(words.optString(i))?.let { add(previous, it, words.optInt(i + 1, 1)) }
            }
        }
    }

    companion object {
        const val START = "^"
        private const val MAX_BEGINNINGS = 4000
        private const val MAX_FOLLOWERS = 32

        /** One spelling for counting: small letters and a straight apostrophe. */
        fun key(word: String): String = Dictionary.normalize(word).replace('’', '\'')

        /** Letters with their marks, or null. Hebrew abbreviations keep the mark at the end, English quotes do not. */
        private fun plain(word: String): String? {
            val start = word.dropWhile { !it.isLetter() }
            val clean = if (MyWords.languageOf(start) == "he") start else start.dropLastWhile { it in "'’" }
            return clean.takeIf { it.length in 1..32 && it.all(PredictionContext::isWordChar) }?.let(::key)
        }

        private fun previousWord(before: String): String =
            PredictionContext.words(before).lastOrNull()?.let(::key) ?: START
    }
}
