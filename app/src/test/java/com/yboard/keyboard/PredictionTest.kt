package com.yboard.keyboard

import com.yboard.keyboard.text.NextWords
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.text.WordLearning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PredictionTest {
    private fun NextWords.counts(before: String) = after(before)?.counts.orEmpty().toMap()

    /** Learns a message the way the keyboard does, word by word. */
    private fun UserWords.write(message: String) =
        Regex("[\\p{L}'’]+").findAll(message).forEach { learn(it.value, before = message.substring(0, it.range.first)) }

    @Test fun remembersWhatFollowedTheLastWordOfTheSentence() {
        val next = NextWords()
        next.record("I am at ", "home")
        next.record("They are AT ", "Home")
        next.record("we were at, well, ", "school")
        next.record("Are you at home? ", "Great")
        next.record("", "great")
        next.record("I don’t ", "know")
        next.record("אני בדרך ", "הביתה")
        assertEquals(mapOf("home" to 2), next.counts("Look at "))
        assertEquals(mapOf("school" to 1), next.counts("well "))
        assertEquals(mapOf("great" to 2), next.counts("New sentence. "))
        assertEquals(mapOf("know" to 1), next.counts("don't "))
        assertEquals(mapOf("הביתה" to 1), next.counts("בדרך "))
        assertNull(next.after("home "))
        assertNull(next.record("I have ", "42"))
        assertNull(next.record("two ", "words here"))
        next.record("she said ", "'hello'")
        next.record("יום ", "ג'")
        assertEquals(mapOf("hello" to 1), next.counts("said "))
        assertEquals(mapOf("ג'" to 1), next.counts("יום "))
    }

    @Test fun aCorrectedWordIsTakenBackOnce() {
        val next = NextWords()
        val first = next.record("see ", "teh")!!
        val second = next.record("see ", "teh")!!
        second()
        second()
        assertEquals(mapOf("teh" to 1), next.counts("see "))
        assertEquals(1, next.after("see ")!!.uses)
        first()
        assertNull(next.after("see "))
    }

    @Test fun keepsTheTrueTotalAndTheUsualWords() {
        val next = NextWords()
        repeat(5) { next.record("the ", "beach") }
        val names = ('a'..'z').flatMap { a -> listOf("x$a", "y$a") }
        names.forEach { next.record("the ", it) }
        val after = next.after("the ")!!
        assertEquals(5 + names.size, after.uses)
        assertEquals(32, after.counts.size)
        assertEquals(5, after.counts["beach"])
        assertEquals(1, after.counts[names.last()])
    }

    @Test fun forgetsTheLeastUsedBeginnings() {
        fun word(number: Int) = number.toString().map { 'a' + (it - '0') }.joinToString("")
        val next = NextWords()
        repeat(2) { next.record("${word(0)} ", "stays") }
        for (number in 1..4500) next.record("${word(number)} ", "once")
        assertEquals(mapOf("stays" to 2), next.counts("${word(0)} "))
        assertEquals(mapOf("once" to 1), next.counts("${word(4500)} "))
        assertNull(next.after("${word(1)} "))
        assertTrue(next.snapshot().count { it == '|' } < 4000)
    }

    @Test fun survivesSavingAndReadsTheOldFormat() {
        val next = NextWords()
        repeat(3) { next.record("I love ", "pizza") }
        next.record("I love ", "Dana's")
        next.record("", "היי")
        val again = NextWords(next.snapshot())
        assertEquals(next.snapshot(), again.snapshot())
        assertEquals(mapOf("pizza" to 3, "dana's" to 1), again.counts("love "))
        assertEquals(4, again.after("love ")!!.uses)

        val old = NextWords("""{"love":["pizza",9,"Dana",1],"i love":["you",3],"^":["Hi",2],"at":["b4",5]}""")
        assertEquals(mapOf("pizza" to 9, "dana" to 1), old.counts("I love "))
        assertEquals(10, old.after("love ")!!.uses)
        assertEquals(mapOf("hi" to 2), old.counts(""))
        assertNull(old.after("at "))
        listOf("", "{", "love", "love x pizza 2", "love 3 pizza").forEach { NextWords(it).after("love ") }
    }

    @Test fun learnedWordsAndWhatFollowedThemStayTogether() {
        val user = UserWords.inMemory("en")
        user.write("I love pizza. I love Dana")
        assertEquals(1, user.count("pizza"))
        assertEquals(mapOf("pizza" to 1, "dana" to 1), user.next.counts("love "))
        assertEquals(mapOf("love" to 2), user.next.counts("I "))   // one letter is no learned word, but it leads to one
        assertEquals(0, user.count("i"))

        val undo = user.record("pasta", 2, "I love ")!!
        assertEquals(mapOf("pizza" to 1, "dana" to 1, "pasta" to 1), user.next.counts("love "))
        undo()
        assertEquals(0, user.count("pasta"))
        assertEquals(mapOf("pizza" to 1, "dana" to 1), user.next.counts("love "))

        assertNull(user.record("th", 1, "on the 4"))
        assertEquals(0, user.count("th"))

        user.learn("Dana", before = "call ")
        user.forget("dana")
        assertEquals(mapOf("pizza" to 1), user.next.counts("love "))
        assertEquals(1, user.next.after("love ")!!.uses)
        assertNull(user.next.after("call "))
        user.clear()
        assertNull(user.next.after("love "))
        assertEquals(0, user.uses())
    }

    @Test fun editingATypedWordMovesItsUseToTheCorrectedOne() {
        val user = UserWords.inMemory("en")
        val learning = WordLearning(user::record)
        // "see teh " -> the caret goes back, "teh" becomes "the", and moving away finishes the word.
        learning.confirm(4, "teh", before = "see ")
        assertEquals(mapOf("teh" to 1), user.next.counts("see "))
        learning.edited(start = 5, before = "see t", removed = "eh", after = " ", inserted = "he", manual = true)
        assertNull(user.next.after("see "))
        learning.moved(8, "see the ", "")
        assertEquals(mapOf("the" to 1), user.next.counts("see "))
        assertEquals(1, user.count("the"))
        assertEquals(0, user.count("teh"))

        // Without the text in front, only the word itself counts.
        learning.confirm(null, "note")
        assertEquals(1, user.count("note"))
        assertNull(user.next.after(""))
    }
}
