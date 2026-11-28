package com.yboard.keyboard.text

/** Combines gesture geometry and model scores with an optional personal tie-breaker. */
object GlideRanking {
    private const val SHAPE_WINDOW = 3.0f
    private const val SHAPE_WEIGHT = 12.0
    private const val CONTEXT_SHAPE_WEIGHT = 5.0
    private const val WEAK_WORD_LOG_PROBABILITY = -5.5
    private const val CONTEXT_ADVANTAGE = 4.0
    private const val MAX_CONTEXT_SHAPE_GAP = 2.0f
    private const val MIN_RECOVERY_LOG_PROBABILITY = -8.0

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

    fun rank(candidates: List<SwipeDecoder.Candidate>, logProbabilities: DoubleArray, user: UserWords? = null): List<String> {
        require(candidates.size == logProbabilities.size)
        val cutoff = shapeCutoff(candidates)
        val ordered = candidates.mapIndexedNotNull { index, candidate ->
            val probability = logProbabilities[index]
            if (!candidate.cost.isFinite() || candidate.cost > cutoff || !probability.isFinite() ||
                (candidate.recovered && probability < MIN_RECOVERY_LOG_PROBABILITY)) return@mapIndexedNotNull null
            val uses = user?.count(Dictionary.normalize(candidate.word)) ?: 0
            Ranked(candidate, probability, probability - SHAPE_WEIGHT * candidate.cost + UserWords.rankingBonus(uses))
        }.sortedByDescending { it.score }
        val baseline = ordered.firstOrNull { !it.candidate.recovered } ?: ordered.firstOrNull() ?: return emptyList()
        val winner = contextualWinner(baseline, ordered)
        return buildList {
            add(winner.candidate.word)
            for (pick in ordered) if (!pick.candidate.recovered) add(pick.candidate.word)
            for (pick in ordered) if (pick.candidate.recovered) add(pick.candidate.word)
        }.distinct().take(4)
    }

    private data class Ranked(val candidate: SwipeDecoder.Candidate, val probability: Double, val score: Double)

    private fun contextualWinner(baseline: Ranked, ordered: List<Ranked>): Ranked {
        // Keep the ordinary geometry weighting when the word already fits the sentence.
        // A much stronger contextual choice can challenge a weak word within a limited shape gap.
        if (baseline.probability >= WEAK_WORD_LOG_PROBABILITY) return baseline
        var winner = baseline
        var best = baseline.score
        for (alternative in ordered) {
            val gap = alternative.candidate.cost - baseline.candidate.cost
            if (gap > MAX_CONTEXT_SHAPE_GAP || alternative.probability - baseline.probability < CONTEXT_ADVANTAGE) continue
            val adjusted = alternative.score + (SHAPE_WEIGHT - CONTEXT_SHAPE_WEIGHT) * gap.coerceAtLeast(0f)
            if (adjusted > best) {
                winner = alternative
                best = adjusted
            }
        }
        return winner
    }
}
