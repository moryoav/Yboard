package com.yboard.keyboard

import com.yboard.keyboard.text.*
import org.junit.Assert.*
import org.junit.Test

class ContextPredictionTest {
    @Test fun sentenceContextResetsAndHandlesBothLanguages() {
        assertEquals(listOf("I", "am", "at"), PredictionContext.words("Finished work. I am at "))
        assertEquals(emptyList<String>(), PredictionContext.words("hello! \n"))
        assertEquals(listOf("אני", "מגיע", "עכשיו"), PredictionContext.words("שלום. אני מגיע עכשיו "))
        assertEquals(listOf("I'm", "working", "on"), PredictionContext.words("I'm working on "))
        assertEquals("tom", PredictionContext.prefix("See you tom"))
        assertEquals("don'", PredictionContext.prefix("I don'"))
        assertEquals("I'm", PredictionContext.prefix("I'm"))
        assertEquals("שָׁלוֹם", PredictionContext.prefix("היי שָׁלוֹם"))
        assertEquals("", PredictionContext.prefix("See you tomorrow "))
    }

    @Test fun baseAndAbsoluteAnchorStayStableAsPrefixGrows() {
        val base = "x".repeat(300) + " See you "
        val a = PredictionContext.position(base, base.length)
        val b = PredictionContext.position(base + "tom", base.length + 3)
        assertTrue(a.sameWord(b))
        assertEquals("tom", b.prefix)
        assertFalse(a.sameWord(b.copy(anchor = b.anchor + 1)))
    }

    @Test fun dictionaryCacheInvalidatesWhenPersonalVocabularyChanges() {
        val user = UserWords.inMemory("en")
        val dictionary = Dictionary.fromLines("en", sequenceOf("hello\t100", "help\t90"))
        val suggestions = Suggester(dictionary, user, "en")
        assertFalse(suggestions.suggest("kerm", 3).suggestions.contains("Kermon"))
        user.learn("Kermon", 2)
        assertTrue(suggestions.suggest("kerm", 3).suggestions.contains("Kermon"))
        user.forget("kermon")
        assertFalse(suggestions.suggest("kerm", 3).suggestions.contains("Kermon"))
        try {
            UserWords.setMyWords(listOf("Kermon"))
            assertTrue(suggestions.suggest("kerm", 3).suggestions.contains("Kermon"))
        } finally { UserWords.setMyWords(emptyList()) }
        assertFalse(suggestions.suggest("kerm", 3).suggestions.contains("Kermon"))
    }
}
