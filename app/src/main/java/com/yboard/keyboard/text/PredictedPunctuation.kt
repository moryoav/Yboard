package com.yboard.keyboard.text

import kotlin.math.ln

internal object PredictedPunctuation {
    val marks = listOf(",", ".")
    private val minimumScore = ln(0.12)

    fun followsWord(before: String): Boolean = before.endsWith(' ') &&
        before.getOrNull(before.length - 2)?.let { it.isDigit() || PredictionContext.isWordChar(it) } == true

    fun canInsertBefore(next: Char?): Boolean = next == null || next.isLetterOrDigit()

    fun best(before: String, words: List<ScoredWord>, punctuation: List<ScoredWord>): String? {
        if (!followsWord(before)) return null
        val mark = punctuation.maxByOrNull { it.score } ?: return null
        val wordScore = words.firstOrNull()?.score ?: Double.NEGATIVE_INFINITY
        return mark.word.takeIf { mark.score >= minimumScore && mark.score >= wordScore }
    }
}
