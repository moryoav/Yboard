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

    /** Learns a message the way the keyboard does, word by word. */
    private fun UserWords.write(message: String, times: Int = 1) = repeat(times) {
        Regex("[\\p{L}'’]+").findAll(message).forEach { learn(it.value, before = message.substring(0, it.range.first)) }
    }

    @Test fun yourOwnWordsAreOfferedFromTheSecondUse() {
        val user = UserWords.inMemory("en")
        user.write("the red zebra ran past the zoo and the other zebra")
        user.write("Zorvik")
        val model = listOf(ScoredWord("zodiac", -9.0), ScoredWord("zone", -9.5))
        assertEquals(listOf("zodiac", "zone"), Suggester.completions("zo", model, null, user))
        user.write("Zorvik")
        assertEquals(listOf("Zorvik", "zodiac", "zone"), Suggester.completions("zo", model, null, user))
        // Without a model, and in a field where nothing personal may be used.
        assertEquals(listOf("Zorvik"), Suggester.completions("zo", emptyList(), null, user))
        assertEquals(listOf("zodiac", "zone"), Suggester.completions("zo", model, null))
        user.forget("zorvik")
        assertEquals(listOf("zodiac", "zone"), Suggester.completions("zo", model, null, user))
        try {
            UserWords.setMyWords(listOf("Zohar"))
            assertEquals(listOf("Zohar"), Suggester.completions("zo", emptyList(), null, UserWords.inMemory("en")))
        } finally { UserWords.setMyWords(emptyList()) }
    }

    @Test fun habitsGrowWithEveryUseAndDependOnTheWordBefore() {
        val user = UserWords.inMemory("en")
        val model = listOf(ScoredWord("morning", -0.7), ScoredWord("luck", -2.0), ScoredWord("evening", -3.0))
        fun next(before: String) = Suggester.completions("", model, null, user, before)
        user.write("good evening")
        assertEquals("morning", next("So good ").first())
        user.write("good evening", times = 5)
        assertEquals(listOf("morning", "evening", "luck"), next("So good "))
        user.write("good evening", times = 20)
        assertEquals(listOf("evening", "morning", "luck"), next("So good "))
        assertEquals("morning", next("See you in the ").first())
        assertEquals("good", next("So good. ").first())   // how this writer starts a sentence
        // Two uses are enough to be offered, also when the model never thinks of the word.
        user.write("good gracious")
        assertFalse("gracious" in next("good "))
        user.write("good gracious")
        assertTrue("gracious" in next("good "))
        assertEquals("gracious", Suggester.completions("gr", listOf(ScoredWord("grief", -7.0)), null, user, "good ").first())
    }

    @Test fun hebrewHabitsWorkTheSameWay() {
        val user = UserWords.inMemory("he")
        val candidates = listOf(ScoredWord("בבוקר", -2.10), ScoredWord("בבית", -2.20))
        assertEquals(listOf("בבוקר", "בבית"), Suggester.completions("בב", candidates, null, user, "אני "))
        user.write("אני בבית", times = 4)
        assertEquals(listOf("בבית", "בבוקר"), Suggester.completions("בב", candidates, null, user, "גם אני "))
        user.clear()
        assertEquals(listOf("בבוקר", "בבית"), Suggester.completions("בב", candidates, null, user, "גם אני "))
    }

    @Test fun placesAreNotWastedOnEndings() {
        fun offered(prefix: String, vararg words: String) =
            Suggester.completions(prefix, words.mapIndexed { i, word -> ScoredWord(word, -1.0 - i) }, null)
        assertEquals(listOf("tomorrow", "tomato"), offered("tom", "tomorrow", "tomorrow-", "tomato", "tomorrow's"))
        assertEquals(listOf("dana's"), offered("dan", "dana's"))
        assertEquals(listOf("it", "it's"), offered("i", "it", "it's"))
        // Once the word itself is typed, the ending is the only thing left to complete.
        assertEquals(listOf("dana", "dana's"), offered("dana", "dana", "dana's", "dana-"))
        assertEquals(listOf("don't"), offered("don", "don’t", "don't").map { it.replace('’', '\'') })
        assertEquals(listOf("Tomorrow"), offered("Tom", "tomorrow"))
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
