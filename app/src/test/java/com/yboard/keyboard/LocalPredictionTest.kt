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

    @Test fun theFullGemmaOfAnEarlierVersionStaysInUseAndTheSetupIsContentWithIt() {
        // Versions before 1.27 could leave several models. From then on Gemma was used, whatever had been chosen before.
        val left = listOf(Variant.GEMMA_FULL, Variant.QWEN3, Variant.QWEN35)
        assertEquals(Variant.GEMMA_FULL, Catalog(left, chosen = "QWEN35").selected)
        assertEquals(Variant.QWEN35, Catalog(left - Variant.GEMMA_FULL, chosen = "QWEN35").selected)
        assertEquals(Variant.QWEN3, Catalog(left - Variant.GEMMA_FULL, chosen = null).selected)
        assertEquals(Catalog(), Catalog(emptyList(), chosen = "QWEN35"))

        val full = Catalog(left, chosen = null)
        assertTrue(full.setup.ready)
        assertFalse(full.gemma.ready)
        assertTrue(full.withGemma(State(downloading = true, bytes = 1)).setup.ready)
        assertEquals(State(ready = true), full.withGemma(State(ready = true)).setup)
        assertFalse(Catalog(retired = Variant.QWEN3).setup.ready)
        assertFalse(Catalog().setup.ready)
    }

    @Test fun fullSentenceSurvivesTheOldContextLimit() {
        val sentence = "I remember " + "the very long conversation about our plans ".repeat(30)
        val input = SentenceContext.capture(sentence + "tom", sentence.length + 3)
        assertEquals(sentence, input.context)
        assertEquals("tom", input.prefix)
        assertTrue(input.context.length > 300)
    }
    @Test fun earlierSentencesOfAMessageAreReadInBothLanguages() {
        val text = "First this. Then this sentence! Current unfinished wor"
        val input = SentenceContext.capture(text, text.length)
        assertEquals("First this. Then this sentence! Current unfinished ", input.context)
        assertEquals("wor", input.prefix)
        val hebrew = "משפט ישן. אני בדרך הביתה. נתראה מחר בב"
        assertEquals("משפט ישן. אני בדרך הביתה. נתראה מחר ", SentenceContext.capture(hebrew, hebrew.length).context)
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

    @Test fun theSentenceCanOutweighAPathThatFitsALittleBetter() {
        val options = listOf(
            SwipeDecoder.Candidate("additive", 1.54f),
            SwipeDecoder.Candidate("approve", 3.52f),
            SwipeDecoder.Candidate("attitude", 2.89f),
        )
        assertEquals("approve", GlideRanking.rank(options, doubleArrayOf(-19.13, -8.37, -16.0)).first())

        val clear = listOf(SwipeDecoder.Candidate("there", 0.65f), SwipeDecoder.Candidate("the", 1.6f))
        assertEquals("there", GlideRanking.rank(clear, doubleArrayOf(-4.4, -0.51)).first())
    }

    @Test fun aLikelyWordFarFromThePathIsLeftOutAndTheOthersKeepTheirOrder() {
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
        // A near miss is judged like the others: here it fits the path and the sentence better.
        assertEquals(listOf("three", "there", "through"), ranked)
        assertEquals(ranked, GlideRanking.rank(candidates, scores))
    }

    @Test fun yourOwnWordsAndHabitsHelpASwipeButDoNotOverrideAClearPath() {
        val user = UserWords.inMemory("en")
        user.write("dinner with Dana and her sister, then we drove home")
        val names = listOf(SwipeDecoder.Candidate("Dana", 0.5f), SwipeDecoder.Candidate("data", 0.4f), SwipeDecoder.Candidate("banana", 0.6f))
        val model = doubleArrayOf(-12.0, -6.0, -9.0)
        assertEquals("data", GlideRanking.rank(names, model).first())
        // One use is enough for a word you type yourself, also after another word.
        assertEquals("Dana", GlideRanking.rank(names, model, user, "I saw ").first())
        val clear = names.map { if (it.word == "Dana") it.copy(cost = 1.9f) else it }
        assertEquals("data", GlideRanking.rank(clear, model, user, "I saw ").first())

        // What you usually write after a word decides between two that fit equally well.
        val candidates = listOf(SwipeDecoder.Candidate("there", 0.3f), SwipeDecoder.Candidate("three", 0.3f))
        val close = doubleArrayOf(-3.0, -3.4)
        user.write("the last three. ", times = 6)
        assertEquals("there", GlideRanking.rank(candidates, close).first())
        assertEquals("three", GlideRanking.rank(candidates, close, user, "in the last ").first())
        user.clear()
        assertEquals("there", GlideRanking.rank(candidates, close, user, "in the last ").first())
    }

    @Test fun howYouBeginMessagesDoesNotDecideANameInAnEmailBox() {
        val user = UserWords.inMemory("he")
        repeat(20) { user.next.record("", "היי") }
        val candidates = listOf(SwipeDecoder.Candidate("חיים", 0.3f), SwipeDecoder.Candidate("היי", 0.3f))
        val model = doubleArrayOf(-5.0, -6.0)
        assertEquals("היי", GlideRanking.rank(candidates, model, user, "").first())
        assertEquals("חיים", GlideRanking.rank(candidates, model, user, null).first())
    }

    @Test fun aWordTypedOnceCanBeSwiped() {
        val user = UserWords.inMemory("en")
        assertFalse(user.swipeCandidates(emptyList(), 'k', true).any { it.word == "Kermon" })
        user.learn("Kermon")
        assertTrue(user.swipeCandidates(emptyList(), 'k', true).any { it.word == "Kermon" })
        assertTrue(user.swipeCandidates(emptyList(), 'k', false).isEmpty())
        // Typing still waits for the second use before it offers the word.
        assertTrue(user.knownWithPrefix("ker").isEmpty())
    }

    @Test fun aFullMemoryForgetsOrdinaryWordsBeforeYourOwn() {
        val letters = 'a'..'z'
        val ordinary = letters.flatMap { a -> letters.flatMap { b -> letters.map { c -> "$a$b$c" } } }.take(3200)
        // A rare abbreviation can be swiped only as long as it is remembered.
        val own = ordinary.take(300).map { "z$it" } + "LCR"
        val often = ordinary.take(150)
        val dictionary = Dictionary.fromLines("en", (ordinary.map { "$it\t120" } + "LCR\t80").asSequence())
        for (known in listOf(dictionary, null)) {
            val user = UserWords.inMemory("en")
            user.dictionary = known
            repeat(8) { often.forEach { user.learn(it) } }
            (own + ordinary.drop(150)).forEach { user.learn(it) }
            assertTrue(user.learnedWords().size in 2800..3000)
            assertTrue(often.all { user.count(it) == 8 })
            // Until the word list is loaded, only how often you use a word counts.
            assertEquals(known != null, own.all { user.count(it.lowercase()) == 1 })
        }
        // Your own words don't push out what you use all the time.
        val user = UserWords.inMemory("en")
        user.dictionary = dictionary
        repeat(8) { user.learn("abc") }
        ordinary.forEach { user.learn("x$it") }
        assertEquals(8, user.count("abc"))
        assertTrue(user.learnedWords().size in 2800..3000)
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
