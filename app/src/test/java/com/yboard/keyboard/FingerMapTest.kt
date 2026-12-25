package com.yboard.keyboard

import com.yboard.keyboard.text.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.random.Random

class FingerMapTest {
    private val width = 100f
    private val keys = Suggester.keyPositions("en").mapValues { (_, p) -> Pt(p.first * width, p.second * 135f) }
    private val words = listOf("people", "should", "with", "look", "nothing", "time", "hello", "pool", "minimum", "because",
        "would", "similar", "question", "problem", "little", "going", "simple", "opinion", "jump", "kids")

    /** A finger that starts on the first key and stops short of the others, more so towards the right. */
    private fun swipe(word: String, short: Float = 0.5f, random: Random = Random(4)): List<Pt> {
        val points = word.mapIndexed { i, letter ->
            val key = keys.getValue(letter)
            if (i == 0) key else Pt(key.x - short * width * (key.x / 1000f) + random.nextInt(-10, 11), key.y + random.nextInt(-10, 11))
        }
        return points.zipWithNext().flatMap { (a, b) -> (0..9).map { Pt(a.x + (b.x - a.x) * it / 10, a.y + (b.y - a.y) * it / 10) } } + points.last()
    }

    private fun taught(times: Int, short: Float = 0.5f) = FingerMap().also { map ->
        repeat(times) { map.learn(words[it % words.size], swipe(words[it % words.size], short, Random(it)), keys, width) }
    }

    @Test fun learnsWhereTheFingerStops() {
        val offsets = taught(100).offsets(keys, width)
        assertEquals(keys.keys, offsets.keys)
        assertEquals(-0.45f, offsets.getValue('l').x, 0.12f)
        assertEquals(-0.12f, offsets.getValue('e').x, 0.1f)
        offsets.values.forEach { assertEquals(0f, it.y, 0.1f) }
        // "v" and "x" never came up, so they follow their neighbours.
        assertTrue(offsets.getValue('x').x > offsets.getValue('v').x)
    }

    @Test fun aFewSwipesChangeLittle() {
        assertTrue(FingerMap().offsets(keys, width).isEmpty())
        val few = taught(1).offsets(keys, width)
        val many = taught(100).offsets(keys, width)
        assertTrue(few.getValue('v').x in many.getValue('v').x..0f)
        assertEquals(0f, few.getValue('v').x, 0.1f)
    }

    @Test fun followsANewHabit() {
        val map = taught(100)
        repeat(200) { map.learn(words[it % words.size], swipe(words[it % words.size], 0f, Random(it)), keys, width) }
        assertEquals(0f, map.offsets(keys, width).getValue('l').x, 0.15f)
    }

    @Test fun ignoresAWordThatDoesNotFitThePath() {
        val map = FingerMap()
        map.learn("quiz", swipe("people"), keys, width)
        map.learn("people", emptyList(), keys, width)
        map.learn("a", swipe("people"), keys, width)
        map.learn("people", listOf(Pt(Float.NaN, 1f)), keys, width)
        assertEquals("", map.snapshot())
    }

    @Test fun survivesSavingAndNonsense() {
        val map = taught(30)
        val again = FingerMap(map.snapshot())
        assertEquals(map.offsets(keys, width), again.offsets(keys, width))
        assertEquals("", FingerMap("x|a b c d|e 1 2|f 1 NaN 2|gg 1 1 1|h -1 0 0").snapshot())
        map.clear()
        assertTrue(map.offsets(keys, width).isEmpty())
    }

    @Test fun anotherLayoutUsesOnlyItsOwnLetters() {
        val hebrew = Suggester.keyPositions("he").mapValues { (_, p) -> Pt(p.first * width, p.second * 135f) }
        assertTrue(taught(30).offsets(hebrew, width).isEmpty())
    }

    @Test fun aShortSwipeFindsItsWordOnceTheHabitIsKnown() {
        val dictionary = File("src/main/assets/dict/en.tsv").useLines { Dictionary.fromLines("en", it) }
        val decoder = SwipeDecoder(dictionary::startingWith)
        val offsets = taught(100, short = 0.8f).offsets(keys, width)
        var before = 0f
        var after = 0f
        for ((i, word) in words.withIndex()) {
            val path = swipe(word, 0.8f, Random(i + 500))
            fun cost(offsets: Map<Char, Pt>) = decoder.decodeForGlide(path, keys, width, offsets).firstOrNull { it.word == word }?.cost ?: 9f
            before += cost(emptyMap())
            after += cost(offsets)
        }
        assertTrue("$before -> $after", after < before / 2)
    }
}
