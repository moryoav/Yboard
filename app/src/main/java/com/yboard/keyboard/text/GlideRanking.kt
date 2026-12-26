package com.yboard.keyboard.text

import kotlin.math.exp
import kotlin.math.ln

/** Picks the word of a swipe: its chance in this sentence, with your habits, against how far the path is from it. */
object GlideRanking {
    private const val SHAPE_WINDOW = 3.0f
    private const val SHAPE_WEIGHT = 5.0
    private const val LEAST_CHANCE = 1e-40

    /** Apply the geometry cutoff before scoring. Recovery matches cannot narrow the regular shortlist. */
    fun eligible(candidates: List<SwipeDecoder.Candidate>): List<SwipeDecoder.Candidate> {
        val cutoff = shapeCutoff(candidates)
        return candidates.filter { it.cost.isFinite() && it.cost <= cutoff }
    }

    private fun shapeCutoff(candidates: List<SwipeDecoder.Candidate>): Float {
        var regularBest = Float.POSITIVE_INFINITY
        var best = Float.POSITIVE_INFINITY
        for (candidate in candidates) {
            if (!candidate.cost.isFinite()) continue
            best = minOf(best, candidate.cost)
            if (!candidate.recovered) regularBest = minOf(regularBest, candidate.cost)
        }
        return (if (regularBest.isFinite()) regularBest else best) + SHAPE_WINDOW
    }

    /** Best first. [before] is the text in front of the swiped word, or null where it isn't part of a message. */
    fun rank(
        candidates: List<SwipeDecoder.Candidate>, logProbabilities: DoubleArray, user: UserWords? = null, before: String? = "",
    ): List<String> {
        require(candidates.size == logProbabilities.size)
        val cutoff = shapeCutoff(candidates)
        val personal = user?.let { PersonalChance(it, before) }
        return candidates.mapIndexedNotNull { index, candidate ->
            val model = logProbabilities[index]
            if (!candidate.cost.isFinite() || candidate.cost > cutoff || !model.isFinite()) return@mapIndexedNotNull null
            val chance = if (personal == null) model
                else ln(personal.of(NextWords.key(candidate.word), exp(model)).coerceAtLeast(LEAST_CHANCE))
            ScoredWord(candidate.word, chance - SHAPE_WEIGHT * candidate.cost)
        }.sortedByDescending { it.score }.map { it.word }.distinct().take(4)
    }
}
