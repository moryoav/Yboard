package com.yboard.keyboard

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.yboard.keyboard.settings.*
import com.yboard.keyboard.text.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class GlideRegressionTest {
    @Test fun clippedWhereRemainsAvailableForContextualRanking() {
        val dict = File("src/main/assets/dict/en.tsv").useLines { Dictionary.fromLines("en", it) }
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val keyPath = "where".map(centers::getValue)
        val decoder = SwipeDecoder(dict::startingWith)
        val path = keyPath.zip("edgre".map(centers::getValue)) { a, b ->
            Pt(a.x + (b.x - a.x) * 0.4f, a.y + (b.y - a.y) * 0.4f)
        }
        val candidates = decoder.decodeScored(path, centers, 100f)
        val scores = mapOf("where" to -4.3, "edge" to -15.2, "wedge" to -17.9)
        val ranked = GlideRanking.rank(candidates, candidates.map { scores[it.word] ?: -25.0 }.toDoubleArray())
        assertEquals("where", ranked.first())
        assertTrue("edge" in ranked)

        val clear = decoder.decodeScored("edge".map(centers::getValue), centers, 100f)
        assertEquals("edge", GlideRanking.rank(clear, clear.map { scores[it.word] ?: -25.0 }.toDoubleArray()).first())
    }

    @Test fun aSwipeThatCurlsAwayAtLiftStillOffersYou() {
        val dict = File("src/main/assets/dict/en.tsv").useLines { Dictionary.fromLines("en", it) }
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val release = centers.getValue('u').let { Pt(it.x - 145f, it.y) }
        val path = "you".map(centers::getValue) + release
        val decoder = SwipeDecoder(dict::startingWith)
        val regular = decoder.decodeScored(path, centers, 100f)
        val expanded = decoder.decodeForGlide(path, centers, 100f)
        assertEquals(regular, expanded.filterNot { it.recovered })
        assertFalse(regular.any { it.word == "you" })
        val scoreable = GlideRanking.eligible(expanded)
        assertTrue(scoreable.any { it.word == "you" && it.recovered })
        val scores = scoreable.map { if (it.word == "you") -1.5 else -18.0 }.toDoubleArray()
        assertEquals("you", GlideRanking.rank(scoreable, scores).first())
    }

    @Test fun nearMissOnTheFirstLetterKeepsSplitInTheShortlist() {
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val decoder = SwipeDecoder { key -> if (key == 's') listOf(WordFreq("split", 140)) else emptyList() }
        for ((miss, near) in listOf(124f to true, 145f to false)) {
            val touch = centers.getValue('s').let { Pt(it.x - miss, it.y) }
            val path = listOf(touch) + "split".map(centers::getValue)
            val regular = decoder.decodeScored(path, centers, 100f)
            val expanded = decoder.decodeForGlide(path, centers, 100f)
            assertEquals(regular, expanded.filterNot { it.recovered })
            assertEquals(near, regular.any { it.word == "split" })
            assertTrue(GlideRanking.eligible(expanded).any { it.word == "split" && it.recovered != near })
        }
    }

    @Test fun aQuarterKeyBeyondTheNeighborStillCounts() {
        val dict = File("src/main/assets/dict/en.tsv").useLines { Dictionary.fromLines("en", it) }
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val decoder = SwipeDecoder(dict::startingWith)
        val stop = "stop".map(centers::getValue)
        for (path in listOf(
            listOf(stop[0].let { Pt(it.x - 126f, it.y) }) + stop.drop(1),
            stop.dropLast(1) + stop.last().let { Pt(it.x - 40f, it.y + 120f) },
        )) assertTrue(decoder.decodeScored(path, centers, 100f).any { it.word == "stop" })
        // Off the letters, the nearest two keys still count.
        val above = "the".map(centers::getValue).let { listOf(Pt(it[0].x + 45f, it[0].y - 160f)) + it }
        assertTrue(decoder.decodeScored(above, centers, 100f).any { it.word == "the" })
    }

    @Test fun rareAbbreviationsWaitUntilYouUseThem() {
        val dict = File("src/main/assets/dict/en.tsv").useLines { Dictionary.fromLines("en", it) }
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 140) }
        val user = UserWords.inMemory("en")
        fun swiped(word: String, personalized: Boolean = true): List<String> {
            val decoder = SwipeDecoder { user.swipeCandidates(dict.startingWith(it), it, personalized) }
            return decoder.decodeForGlide(word.map(centers::getValue), centers, 100f).map { it.word }
        }
        for (personalized in listOf(true, false)) {
            assertTrue("let" in swiped("let", personalized))
            assertFalse("LCR" in swiped("lcr", personalized))
            assertTrue("PC" in swiped("pc", personalized))
        }
        user.learn("lcr")
        assertTrue("LCR" in swiped("lcr"))
        try {
            UserWords.setMyWords(listOf("LCT"))
            assertTrue("LCT" in swiped("lct"))
            assertTrue("LCT" in swiped("lct", personalized = false))
        } finally { UserWords.setMyWords(emptyList()) }
    }
    @Test fun appSuggestionFlagsDoNotDisableGlide() {
        val plain = InputType.TYPE_CLASS_TEXT
        val keep = plain or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        for (type in listOf(plain, keep, plain or InputType.TYPE_TEXT_VARIATION_FILTER,
            plain or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)) {
            assertTrue(EditorPolicy.glide(type))
            assertTrue(EditorPolicy.suggestions(type))
        }
        assertTrue(EditorPolicy.glide(plain or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
        assertTrue(EditorPolicy.glide(plain or InputType.TYPE_TEXT_VARIATION_URI))
        assertFalse(EditorPolicy.glide(plain or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(EditorPolicy.glide(InputType.TYPE_CLASS_NUMBER))
        assertFalse(EditorPolicy.personalized(keep, EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
    }

    @Test fun formSuggestionsLeaveTheToolsInMessageBoxes() {
        val plain = InputType.TYPE_CLASS_TEXT
        for (type in listOf(plain, plain or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)) {
            assertTrue(EditorPolicy.inlineAutofill(type, EditorInfo.IME_ACTION_NEXT))
            val lines = type or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            assertFalse(EditorPolicy.inlineAutofill(lines, EditorInfo.IME_ACTION_NONE))
            assertTrue(EditorPolicy.inlineAutofill(lines, EditorInfo.IME_ACTION_NONE, offered = true))
            assertFalse(EditorPolicy.inlineAutofill(lines, EditorInfo.IME_ACTION_SEND, offered = true))
        }
        assertFalse(EditorPolicy.inlineAutofill(plain or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, 0, offered = true))
        assertTrue(EditorPolicy.inlineAutofill(InputType.TYPE_CLASS_NUMBER, EditorInfo.IME_ACTION_SEND))
    }

    @Test fun automationAndAffirmationRemainDistinctWithRoundedNoisyPaths() {
        val dict = Dictionary.fromLines("en", File("src/main/assets/dict/en.tsv").readLines().asSequence())
        val centers = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * 100, p.second * 135 + 67) }
        val decoder = SwipeDecoder { dict.startingWith(it) }
        for (word in listOf("automation", "affirmation", "automatic", "application", "information", "confirmation")) {
            var top = 0
            var offered = 0
            val misses = mutableListOf<String>()
            repeat(30) { trial ->
                val path = SwipeDecoderTest.swipe(word, centers, Random(trial + 81), noise = 0.32f)
                val result = decoder.decode(path, centers, 100f)
                if (result.firstOrNull()?.lowercase() == word) top++
                else misses.add("$trial:$result")
                if (result.any { it.equals(word, true) }) offered++
            }
            println("$word: $top/30 first, $offered/30 offered $misses")
            assertTrue("$word first=$top", top >= 27)
            assertTrue("$word offered=$offered", offered >= 29)
        }
    }

    @Test fun personalUsageBoostsExistingDictionaryWordsAndCanBeDisabled() {
        val user = UserWords.inMemory("en")
        val base = listOf(WordFreq("automation", 100), WordFreq("affirmation", 87))
        repeat(8) { user.learn("automation") }
        assertEquals(164, user.swipeCandidates(base, 'a', true).first { it.word == "automation" }.freq)
        assertEquals(87, user.swipeCandidates(base, 'a', true).first { it.word == "affirmation" }.freq)
        assertEquals(base, user.swipeCandidates(base, 'a', false))
        user.learn("Yoav", 2)
        assertTrue(user.swipeCandidates(emptyList(), 'y', true).any { it.word == "Yoav" })
    }

    @Test fun everyAiFeatureSurvivesSettingsRoundTripAndUsesExplicitReasoning() {
        var models = AiModels()
        AiFeature.entries.forEach { models = models.with(it, AiModel("chosen-${it.name}", "low")) }
        val settings = YboardSettings(aiModels = models)
        assertEquals(settings, YboardSettings.fromJson(settings.toJson()))
        assertEquals("gpt-6-luna", AiModels()[AiFeature.PREDICTION].model)
        assertEquals("none", AiModels()[AiFeature.PREDICTION].reasoning)
        assertNull(AiModel("gpt-4.1-mini").reasoning)
        assertEquals("none", AiModel("gpt-5.4-nano").reasoning)
        assertNull(AiModel("gpt-5.4-nano", "default").reasoning)
    }
}
