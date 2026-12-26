package com.yboard.keyboard

import android.text.InputType
import com.yboard.keyboard.keyboard.KeyDef
import com.yboard.keyboard.keyboard.KeyType
import com.yboard.keyboard.keyboard.Layouts
import com.yboard.keyboard.keyboard.Mode
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.EditorPolicy
import com.yboard.keyboard.text.EmailHelper
import com.yboard.keyboard.text.EmailHelper.Chip
import com.yboard.keyboard.ui.SettingsIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailTest {

    @Test
    fun addressBeingTyped() {
        assertEquals("dana@gm", EmailHelper.token("hi dana@gm"))
        assertEquals("b@x.com", EmailHelper.token("a@x.com, b@x.com"))
        assertEquals("", EmailHelper.token("a@x.com "))
    }

    @Test
    fun endingsBeforeTheAt() {
        // Empty box: nothing, so the tools stay. While typing: the usual endings, @gmail.com in the middle.
        assertEquals(listOf(null, null, null), EmailHelper.chips(""))
        assertEquals(listOf(Chip("@walla.co.il"), Chip("@gmail.com"), Chip("@hotmail.com")), EmailHelper.chips("yossi"))
        // Hebrew: you're looking for a contact by name.
        assertEquals(listOf(null, null, null), EmailHelper.chips("יוסי"))
    }

    @Test
    fun domainsAfterTheAt() {
        assertEquals(listOf(Chip("walla.co.il"), Chip("gmail.com"), Chip("hotmail.com")), EmailHelper.chips("dana@"))
        assertEquals(listOf(null, Chip("hotmail.com", "ho"), null), EmailHelper.chips("dana@ho"))
        assertEquals(listOf(null, Chip("gmail.com", "G"), null), EmailHelper.chips("dana@G"))
        assertEquals(listOf(Chip(".co.il"), Chip(".com"), Chip(".net")), EmailHelper.chips("dana@company"))
        assertEquals(listOf(null, null, null), EmailHelper.chips("dana@gmail.com"))
        assertEquals(listOf(null, null, null), EmailHelper.chips("dana@company.co"))
    }

    @Test
    fun spacesBetweenNamesButNotInsideAnAddress() {
        // To in a mail app: "dana levi", but "dana.levi" and "dana7".
        assertFalse(EmailHelper.sameAddress('a', 'l', webPage = false))
        assertFalse(EmailHelper.sameAddress(',', 'l', webPage = false))
        assertTrue(EmailHelper.sameAddress('.', 'l', webPage = false))
        assertTrue(EmailHelper.sameAddress('a', '7', webPage = false))
        // A web page takes one address, or several with commas. Hebrew is still a name.
        assertTrue(EmailHelper.sameAddress('a', 'l', webPage = true))
        assertFalse(EmailHelper.sameAddress(',', 'l', webPage = true))
        assertFalse(EmailHelper.sameAddress('ה', 'ל', webPage = true))
    }

    @Test
    fun hintInTheLanguageOfTheLetters() {
        assertEquals("Contact: ", EmailHelper.hint("en"))
        val hebrew = EmailHelper.hint("he")
        assertTrue(hebrew.any { it in 'א'..'ת' })
        assertFalse(hebrew.any { it in 'a'..'z' || it in 'A'..'Z' })
        // The next name follows after a space, as after the names in the box.
        assertTrue(hebrew.endsWith(", "))
    }

    @Test
    fun smallLettersInAnAddress() {
        assertEquals(listOf("dana", "dan", "zorvikan", "דנה", "ג'ני"),
            listOf("Dana", "Dan's", "zorvikan", "דנה", "ג'ני").map(EmailHelper::plain))
    }

    @Test
    fun swipesButNoPredictionsInAddressBoxes() {
        val text = InputType.TYPE_CLASS_TEXT
        val app = text or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        val page = text or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        val url = text or InputType.TYPE_TEXT_VARIATION_URI
        for (type in listOf(app, page, url)) {
            assertTrue(EditorPolicy.address(type))
            assertTrue(EditorPolicy.glide(type))
            assertFalse(EditorPolicy.suggestions(type))
        }
        assertEquals(listOf(true, true, false), listOf(app, page, url).map(EditorPolicy::email))
        assertEquals(listOf(false, true, false), listOf(app, page, url).map(EditorPolicy::webEmail))
        // The same numbers mean something else for a number box.
        val number = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        for (type in listOf(text, text or InputType.TYPE_TEXT_VARIATION_PASSWORD, number)) assertFalse(EditorPolicy.address(type))
    }

    @Test
    fun emailKeys() {
        fun bottomRow(language: String, multiLang: Boolean, email: Boolean = true) =
            Layouts.build(Mode.LETTERS, language, numberRow = false, multiLang, email).rows.last().keys
        for (multiLang in listOf(true, false)) {
            val row = bottomRow("en", multiLang)
            val labels = row.map { it.label }
            assertTrue("@" in labels)
            assertTrue(".com" in labels)
            assertFalse(row.any { it.type == KeyType.COMMA })
            assertEquals(multiLang, row.any { it.type == KeyType.GLOBE })
            assertEquals(10f, row.sumOf { it.width.toDouble() }.toFloat(), 0.001f)
            // No key moves when you switch to Hebrew.
            assertEquals(row, bottomRow("he", multiLang))
        }
        // Normal boxes keep the comma, and 🌐 has the same place in both.
        val normal = bottomRow("en", multiLang = true, email = false)
        assertTrue(normal.any { it.type == KeyType.COMMA })
        assertFalse(normal.any { it.label == ".com" })
        fun globeAt(row: List<KeyDef>) = row.takeWhile { it.type != KeyType.GLOBE }.sumOf { it.width.toDouble() }
        assertEquals(globeAt(normal), globeAt(bottomRow("en", multiLang = true)), 0.001)
    }

    @Test
    fun emailLanguages() {
        val both = listOf("en", "he")
        assertEquals(both, YboardSettings().languagesIn(emailBox = true))
        // With only Hebrew turned on, addresses still need English and names Hebrew.
        assertEquals(both, YboardSettings(english = false).languagesIn(emailBox = true))
        assertEquals(listOf("he"), YboardSettings(english = false).languagesIn(emailBox = false))
        assertEquals(listOf("en"), YboardSettings(hebrew = false).languagesIn(emailBox = true))
    }

    @Test
    fun settingsAreSaved() {
        val s = YboardSettings(emailHelpers = false, autofillChips = false)
        assertEquals(s, YboardSettings.fromJson(s.toJson()))
        assertTrue(YboardSettings().emailHelpers)
        assertTrue(YboardSettings().autofillChips)
    }

    /** Up to 1.36.1 you could save your own address. */
    @Test
    fun settingsWithAnAddressStillLoad() {
        val old = YboardSettings(emailHelpers = false).toJson().replaceFirst("{", "{\"myEmail\":\"dana.levi@example.com\",")
        assertEquals(YboardSettings(emailHelpers = false), YboardSettings.fromJson(old))
    }

    @Test
    fun searchFindsFormFillingByItsOldName() {
        for (query in listOf("Passwords & codes", "form completion", "address", "card", "סיסמה"))
            assertTrue(query, SettingsIndex.search(query).any { it.title == "Form filling" })
    }
}
