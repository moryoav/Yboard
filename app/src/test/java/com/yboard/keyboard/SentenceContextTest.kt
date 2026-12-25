package com.yboard.keyboard

import com.yboard.keyboard.text.SentenceContext
import org.junit.Assert.*
import org.junit.Test

class SentenceContextTest {
    private val message = (1..400).joinToString(" ") { "Sentence number $it is here." }

    @Test fun readsTheWholeMessage() {
        val text = "Hi Dana! I got the tickets. The show starts at eight\nShould we eat before? I can be there at sev"
        val input = SentenceContext.capture(text, text.length)
        assertEquals("sev", input.prefix)
        assertEquals(text.dropLast(3), input.context)
        assertEquals("", SentenceContext.capture("", 0).context)
    }

    @Test fun aLongTextIsReadFromASentenceAndTheStartStaysInPlace() {
        val starts = LinkedHashSet<Int>()
        for (length in 1..message.length) {
            val input = SentenceContext.capture(message.take(length), length)
            val start = length - input.prefix.length - input.context.length
            starts.add(start)
            assertTrue("$length: ${input.context.length}", input.context.length <= 2000)
            if (length > 2000) assertTrue(input.context.length >= 699 && input.context.startsWith("Sentence number "))
        }
        // One move for every 1,000 characters, however many keys are pressed in between.
        assertEquals(message.length / 1000, starts.size)
    }

    @Test fun theStartDoesNotDependOnHowMuchTheEditorReturns() {
        val whole = SentenceContext.capture(message, message.length)
        for (part in listOf(3000, 5123, 7000)) {
            assertEquals(whole.context, SentenceContext.capture(message.takeLast(part), message.length).context)
        }
        // Editors that do not say where the text is still get a sentence start.
        assertTrue(SentenceContext.capture(message.takeLast(5123), -1).context.startsWith("Sentence number "))
    }

    @Test fun aTextWithoutSentencesIsCutBetweenWords() {
        val words = (1..1500).joinToString(" ") { "word$it" }
        val context = SentenceContext.capture(words, words.length).context
        assertTrue(context.length in 990..2000 && context.startsWith("word"))
        val solid = "x".repeat(5000) + " "
        assertTrue(SentenceContext.capture(solid, solid.length).context.length <= 2001)
    }
}
