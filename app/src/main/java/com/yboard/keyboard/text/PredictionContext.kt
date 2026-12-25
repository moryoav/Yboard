package com.yboard.keyboard.text

/** The end of the current sentence, for learning and for finding the word being typed. */
object PredictionContext {
    private const val MAX_BEFORE = 300
    private val tokens = Regex("[\\p{L}\\p{M}]+(?:['’׳״][\\p{L}\\p{M}]+)*")
    private val boundary = Regex("[.!?。！？\\n\\r:;]")

    fun words(before: String): List<String> {
        val tail = before.takeLast(MAX_BEFORE).split(boundary).last()
        return tokens.findAll(tail).map { it.value }.toList()
    }

    fun isWordChar(char: Char) = char.isLetter() || Character.getType(char) == Character.NON_SPACING_MARK.toInt() || char in "'’׳״"

    fun prefix(before: String): String {
        var index = before.length
        while (index > 0 && isWordChar(before[index - 1])) index--
        return before.substring(index).trimStart('\'', '’', '׳', '״')
    }
}
