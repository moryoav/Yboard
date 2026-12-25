package com.yboard.keyboard.text

/** The text the model reads: the whole message so far, or the last part of a long one. */
object SentenceContext {
    const val READ_LIMIT = 32_768
    private const val STEP = 1000
    private const val LONGEST_SEARCH = 300
    private val ending = Regex("[.!?。！？]+[\"'’”)]*(?=\\s|$)|[\\n\\r]+")
    data class Input(val context: String, val prefix: String, val before: String, val cursor: Int) {
        val anchor get() = cursor - prefix.length
        fun sameWord(other: Input) = context == other.context && anchor == other.anchor
    }

    fun capture(before: String, cursor: Int): Input {
        val prefix = PredictionContext.prefix(before)
        val base = before.dropLast(prefix.length)
        return Input(base.substring(start(base, cursor - before.length)).trimStart(), prefix, before, cursor)
    }

    /**
     * Texts of up to 2,000 characters are read from the beginning. After that the start moves on 1,000 characters
     * at a time, to the next sentence, and stays there while you type: every move makes the model read it all again.
     * [offset] is the number of characters in front of [text].
     */
    private fun start(text: String, offset: Int): Int {
        val skipped = offset.coerceAtLeast(0)
        val earliest = ((skipped + text.length) / STEP - 1) * STEP - skipped
        if (earliest <= 0) return 0
        val sentence = ending.find(text, earliest)?.range?.last?.plus(1)
        if (sentence != null && sentence <= earliest + LONGEST_SEARCH) return sentence
        return text.indexOfFirst(earliest) { it.isWhitespace() }
    }

    private inline fun String.indexOfFirst(from: Int, matches: (Char) -> Boolean): Int {
        for (i in from until length) if (matches(this[i])) return i
        return from
    }
}
