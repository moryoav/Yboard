package com.yboard.keyboard

import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.Dictionary
import com.yboard.keyboard.text.MyWords
import com.yboard.keyboard.text.Suggester
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.voice.OpenAi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class MyWordsTest {

    companion object {
        lateinit var en: Dictionary
        lateinit var he: Dictionary

        @BeforeClass
        @JvmStatic
        fun setup() {
            en = Dictionary.fromLines("en", File("src/main/assets/dict/en.tsv").readLines(Charsets.UTF_8).asSequence())
            he = Dictionary.fromLines("he", File("src/main/assets/dict/he.tsv").readLines(Charsets.UTF_8).asSequence())
        }
    }

    @After
    fun noWordsLeftBehind() = UserWords.setMyWords(emptyList())

    // ------------------------------------------------------------- my words

    @Test
    fun typingWordsIntoTheApp() {
        assertEquals(listOf("Yoav", "Moran", "Tel-Aviv"), MyWords.parse(" Yoav, Moran  Tel-Aviv. "))
        assertEquals(listOf("צ׳יפס", "WhatsApp"), MyWords.parse("צ׳יפס / WhatsApp"))
        assertNull(MyWords.problem("Yoav"))
        assertNull(MyWords.problem("יואב"))
        assertNull(MyWords.problem("rock'n'roll"))
        assertNotNull(MyWords.problem("a"))
        assertNotNull(MyWords.problem("R2D2"))
        assertNotNull(MyWords.problem("Yoavיואב"))
        assertEquals("he", MyWords.languageOf("יואב"))
        assertEquals("en", MyWords.languageOf("Yoav"))
    }

    @Test
    fun addingAndRemoving() {
        var list = MyWords.add(emptyList(), listOf("Yoav", "Moran"))
        assertEquals(listOf("Yoav", "Moran"), list)
        list = MyWords.add(list, listOf("WhatsApp", "yoav"))   // newest first, no duplicates
        assertEquals(listOf("WhatsApp", "yoav", "Moran"), list)
        assertEquals(listOf("WhatsApp", "Moran"), MyWords.remove(list, "YOAV"))
    }

    @Test
    fun savedWithSettings() {
        val s = YboardSettings(myWords = listOf("Yoav", "יואב"))
        assertEquals(s, YboardSettings.fromJson(s.toJson()))
        assertTrue(YboardSettings().myWords.isEmpty())
    }

    @Test
    fun yourWordsShowUpWhileTyping() {
        UserWords.setMyWords(listOf("Yoavi", "Shmulik", "WhatsApp", "יואבי"))
        val user = UserWords.inMemory("en")
        assertTrue(user.isKnown("yoavi"))
        assertFalse(UserWords.inMemory("he").isKnown("yoavi"))   // each word goes to its own language
        assertTrue(UserWords.inMemory("he").isKnown("יואבי"))

        val s = Suggester(en, user, "en")
        // A completion as you type it...
        assertTrue(s.suggest("shmu").suggestions.contains("Shmulik"))
        // ...never "corrected" away...
        val r = s.suggest("Shmulik")
        assertTrue(r.known)
        assertNull(r.autoCorrect)
        // ...a typo fixes to it, and small letters become your spelling.
        assertEquals("Shmulik", s.suggest("Shmulok").autoCorrect)
        assertEquals("WhatsApp", s.suggest("whatsapp").autoCorrect)

        val h = Suggester(he, UserWords.inMemory("he"), "he")
        assertTrue(h.suggest("יואב").suggestions.contains("יואבי") || h.suggest("יוא").suggestions.contains("יואבי"))
    }

    @Test
    fun learnedWordListIncludesSingleUsesAndRemovesOnlyTheSelectedEntry() {
        UserWords.setMyWords(listOf("OnlyManual", "Zohar"))
        val english = UserWords.inMemory("en")
        val hebrew = UserWords.inMemory("he")
        english.learn("Zohar", 2)
        english.learn("avocado")
        hebrew.learn("זוהר")

        assertEquals(listOf("avocado", "Zohar"), english.learnedWords().map { it.spelling })
        assertEquals(listOf("זוהר"), hebrew.learnedWords().map { it.spelling })

        english.forget(english.learnedWords().last().normalized)
        assertEquals(listOf("avocado"), english.learnedWords().map { it.spelling })
        assertTrue(english.isMine("zohar"))
        assertEquals(listOf("זוהר"), hebrew.learnedWords().map { it.spelling })

        hebrew.forget(hebrew.learnedWords().single().normalized)
        assertTrue(hebrew.learnedWords().isEmpty())
        assertEquals(0, hebrew.count("זוהר"))
    }

    @Test
    fun everydayWordsKeepTheirSmallLetters() {
        UserWords.setMyWords(listOf("Apple"))
        val s = Suggester(en, UserWords.inMemory("en"), "en")
        assertNull(s.suggest("apple").autoCorrect)
    }

    @Test
    fun voiceTypingKnowsYourWords() {
        val prompt = OpenAi.speechPrompt(listOf("Shmulik", "יואבי"))
        assertTrue(prompt.contains("Shmulik, יואבי"))
        val many = (1..100).map { "CustomWord$it" }
        val limited = OpenAi.speechPrompt(many)
        assertTrue(limited.contains("CustomWord60"))
        assertFalse(limited.contains("CustomWord61"))
    }
}
