package com.yboard.keyboard.text

/**
 * Mixes the model's chance of a word with your own habits: how often you use the word at all, and how often it
 * followed the word before it. One use says next to nothing. The more often you used that previous word, the
 * more its history counts, and after about twenty times it weighs as much as the model. Without a text before
 * the word, only how often you use it counts.
 */
internal class PersonalChance(private val user: UserWords, before: String?) {
    private val uses = user.uses().coerceAtLeast(1)
    private val after = before?.let(user.next::after)
    private val seen = after?.counts?.values?.sumOf(::beyondChance) ?: 0.0

    /** What you wrote here at least twice, even if the model does not think of it. */
    val expected: Collection<String> get() = after?.counts?.filterValues { it >= 2 }?.keys.orEmpty()

    /** [word] as in [NextWords.key], [model] is the model's chance from 0 to 1. */
    fun of(word: String, model: Double): Double {
        val chance = (1 - OWN_SHARE) * model + OWN_SHARE * user.count(word) / uses
        if (after == null) return chance
        val here = after.counts[word]?.let(::beyondChance) ?: 0.0
        return (here + (MODEL_USES + after.uses - seen) * chance) / (MODEL_USES + after.uses)
    }

    private fun beyondChance(count: Int): Double = (count - 0.9).coerceAtLeast(0.0)

    private companion object {
        const val OWN_SHARE = 0.05
        const val MODEL_USES = 16
    }
}
