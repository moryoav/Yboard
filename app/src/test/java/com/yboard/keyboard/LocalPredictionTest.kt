package com.yboard.keyboard

import com.yboard.keyboard.local.QwenModel.Catalog
import com.yboard.keyboard.local.QwenModel.State
import com.yboard.keyboard.local.QwenModel.Variant
import com.yboard.keyboard.text.*
import org.junit.Assert.*
import org.junit.Test

class LocalPredictionTest {
    @Test fun retiredModelStaysInUseOnlyUntilGemmaIsReady() {
        val empty = Catalog()
        assertEquals(Variant.GEMMA, empty.selected)
        assertFalse(empty[empty.selected].ready)

        val downloading = Catalog(retired = Variant.QWEN35).withGemma(State(downloading = true, bytes = 1))
        assertEquals(Variant.QWEN35, downloading.selected)
        assertTrue(downloading[Variant.QWEN35].ready)
        assertFalse(downloading[Variant.QWEN3].ready)

        val replaced = downloading.withGemma(State(ready = true))
        assertEquals(Variant.GEMMA, replaced.selected)
        assertTrue(replaced[Variant.GEMMA].ready)
        assertFalse(replaced[Variant.QWEN35].ready)
        // Removing Gemma later must not bring the deleted model back.
        assertEquals(empty, replaced.withGemma(State()))
    }

    @Test fun fullSentenceSurvivesTheOldContextLimit() {
        val sentence = "I remember " + "the very long conversation about our plans ".repeat(30)
        val input = SentenceContext.capture(sentence + "tom", sentence.length + 3)
        assertEquals(sentence, input.context)
        assertEquals("tom", input.prefix)
        assertTrue(input.context.length > 300)
    }
    @Test fun retainsPreviousSentenceAndCurrentSentenceInBothLanguages() {
        val text = "Discard this. Keep this sentence! Current unfinished wor"
        val input = SentenceContext.capture(text, text.length)
        assertEquals("Keep this sentence! Current unfinished ", input.context)
        assertEquals("wor", input.prefix)
        val hebrew = "משפט ישן. אני בדרך הביתה. נתראה מחר בב"
        assertEquals("אני בדרך הביתה. נתראה מחר ", SentenceContext.capture(hebrew, hebrew.length).context)
        assertEquals("בב", SentenceContext.capture(hebrew, hebrew.length).prefix)
    }
    @Test fun onlyCompatiblePrefixUpdatesShareAWordAnchor() {
        val first = SentenceContext.capture("See you ", 8)
        assertTrue(first.sameWord(SentenceContext.capture("See you tom", 11)))
        assertFalse(first.sameWord(SentenceContext.capture("See you ", 25)))
        assertFalse(first.sameWord(SentenceContext.capture("See me t", 8)))
        assertEquals("don't", SentenceContext.capture("I don't", 7).prefix)
    }
    @Test fun modelContextCanResolveAmbiguousGeometry() {
        val candidates = listOf(SwipeDecoder.Candidate("three", 0.1f), SwipeDecoder.Candidate("there", 0.2f))
        assertEquals("there", GlideRanking.rank(candidates, doubleArrayOf(-8.0, -2.0)).first())
        assertEquals("three", GlideRanking.rank(candidates, doubleArrayOf(-2.0, -8.0)).first())
    }
    @Test fun geometryStillRejectsImpossibleModelChoicesAndInvalidScores() {
        val candidates = listOf(SwipeDecoder.Candidate("there", 0f), SwipeDecoder.Candidate("unrelated", 9f), SwipeDecoder.Candidate("bad", 0.2f))
        assertEquals(listOf("there"), GlideRanking.rank(candidates, doubleArrayOf(-8.0, -0.01, Double.NaN)))
    }

    @Test fun strongEnoughContextCanOverrideAWeakGlideWord() {
        val options = listOf(
            SwipeDecoder.Candidate("additive", 1.54f),
            SwipeDecoder.Candidate("approve", 3.52f),
            SwipeDecoder.Candidate("attitude", 2.89f),
        )
        assertEquals("approve", GlideRanking.rank(options, doubleArrayOf(-19.13, -8.37, -16.0)).first())

        val clear = listOf(SwipeDecoder.Candidate("there", 0.65f), SwipeDecoder.Candidate("the", 1.27f))
        assertEquals("there", GlideRanking.rank(clear, doubleArrayOf(-4.4, -0.51)).first())
    }

    @Test fun geometryPruningPreservesModelOrderAndRegularCandidates() {
        val candidates = listOf(
            SwipeDecoder.Candidate("there", 2f),
            SwipeDecoder.Candidate("through", 4.5f),
            SwipeDecoder.Candidate("unrelated", 5.1f),
            SwipeDecoder.Candidate("three", 0.4f, recovered = true),
        )
        val scores = doubleArrayOf(-3.0, -12.0, -0.01, -0.01)
        val retained = GlideRanking.eligible(candidates)
        assertEquals(listOf("there", "through", "three"), retained.map { it.word })
        val ranked = GlideRanking.rank(retained, doubleArrayOf(scores[0], scores[1], scores[3]))
        assertEquals("there", ranked.first())
        assertEquals(GlideRanking.rank(candidates, scores), ranked)
    }

    @Test fun recoveryDoesNotInsertAWordWithoutLanguageSupport() {
        val candidates = listOf(
            SwipeDecoder.Candidate("you", 2f, recovered = true),
            SwipeDecoder.Candidate("toy", 2.2f, recovered = true),
        )
        assertTrue(GlideRanking.rank(candidates, doubleArrayOf(-10.0, -16.0)).isEmpty())
        assertEquals(listOf("you"), GlideRanking.rank(candidates, doubleArrayOf(-5.0, -16.0)))
    }

    @Test fun learnedUsageBreaksCloseGlideTiesAndPreservesClearWinners() {
        val user = UserWords.inMemory("en")
        user.learn("Automation", 7)
        val candidates = listOf(SwipeDecoder.Candidate("automaton", 0f), SwipeDecoder.Candidate("automation", 0f))
        val close = doubleArrayOf(-2.10, -2.20)
        assertEquals("automaton", GlideRanking.rank(candidates, close).first())
        assertEquals("automation", GlideRanking.rank(candidates, close, user).first())
        user.learn("automation", 100)
        assertEquals(0.25, UserWords.rankingBonus(user.count("automation")), 0.0)
        assertEquals("automaton", GlideRanking.rank(candidates, doubleArrayOf(-2.10, -2.40), user).first())
        val clearPath = listOf(candidates[0], candidates[1].copy(cost = 0.04f))
        assertEquals("automaton", GlideRanking.rank(clearPath, close, user).first())
    }

    @Test fun personalCompletionOnlyRanksMatchingCandidatesForTypedPrefixes() {
        val user = UserWords.inMemory("en")
        user.learn("automation", 7)
        user.learn("example", 100)
        val candidates = listOf(ScoredWord("automaton", -2.10), ScoredWord("automation", -2.20), ScoredWord("example", -2.21))
        assertEquals(listOf("automation", "automaton"), Suggester.modelCompletions("automat", candidates, null, user))
        assertEquals(listOf("Automaton", "Automation"), Suggester.modelCompletions("Automat", candidates, null, null))
        assertEquals(listOf("automaton", "automation", "example"), Suggester.modelCompletions("", candidates, null, user))
    }

    @Test fun hebrewCountsUseTheSameCompletionBonus() {
        val user = UserWords.inMemory("he")
        user.learn("בבית", 4)
        val candidates = listOf(ScoredWord("בבוקר", -2.10), ScoredWord("בבית", -2.20))
        assertEquals(listOf("בבית", "בבוקר"), Suggester.modelCompletions("בב", candidates, null, user))
        user.clear()
        assertEquals(listOf("בבוקר", "בבית"), Suggester.modelCompletions("בב", candidates, null, user))
    }
    @Test fun productionGestureCostsDoNotUseWordFrequency() {
        val centers = "qwertyuiop".mapIndexed { i, c -> c to Pt(i.toFloat(), 0f) }.toMap() +
            "asdfghjkl".mapIndexed { i, c -> c to Pt(i + 0.5f, 1f) }.toMap() +
            "zxcvbnm".mapIndexed { i, c -> c to Pt(i + 1.5f, 2f) }.toMap()
        val path = "there".map { centers.getValue(it) }
        fun decode(frequency: Int) = SwipeDecoder { c -> if (c == 't') listOf(WordFreq("there", frequency)) else emptyList() }
            .decodeScored(path, centers, 1f)
        assertEquals(decode(1), decode(255))
        assertEquals("there", decode(1).first().word)
    }
}
