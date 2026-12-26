package com.yboard.keyboard

import com.yboard.keyboard.text.EmojiList
import com.yboard.keyboard.text.EmojiLook
import com.yboard.keyboard.text.EmojiPerson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EmojiListTest {

    private fun list(canDraw: (String) -> Boolean = { true }) =
        File("src/main/assets/emoji/keywords.tsv").useLines(Charsets.UTF_8) { EmojiList(it, canDraw) }

    private val all = list()
    private fun category(icon: String) = all.categories.single { it.icon == icon }.emoji

    @Test
    fun everyEmojiIsOnTheScreenOrBehindOneThatIs() {
        val shown = all.categories.flatMap { it.emoji }
        assertEquals(shown.size, shown.toSet().size)
        assertEquals(all.entries.map { it.emoji }.toSet(), shown.flatMap { e -> all.options(e).map { it.first() } + all.options(e)[0] }
            .filter { EmojiList.tone(it) == 0 }.toSet())
        assertEquals(listOf("😀", "❤️", "👋", "🐶", "🍔", "🚗", "⚽", "💡", "🔣", "🏳️"), all.categories.map { it.icon })
        assertTrue(all.categories.all { it.en.isNotBlank() && it.he.isNotBlank() && it.emoji.size > 40 })
    }

    @Test
    fun whatPeopleUseMostComesFirst() {
        assertEquals(listOf("❤️", "🧡", "💛", "💚", "💙", "💜"), category("❤️").take(6))
        assertTrue(category("❤️").take(30).containsAll(listOf("🔥", "✨", "💯", "✅", "❌")))
        assertEquals(listOf("🇮🇱", "🇺🇸", "🇬🇧"), category("🏳️").take(3))
    }

    @Test
    fun skinTonesGoAfterEveryHandAndPerson() {
        assertEquals("👍🏽", EmojiList.withTone("👍", 3))
        assertEquals("👍", EmojiList.withTone("👍", 0))
        assertEquals("✌🏿", EmojiList.withTone("✌️", 5))
        assertEquals("🕵🏻‍♀️", EmojiList.withTone("🕵️‍♀️", 1))
        assertEquals("🧑🏾‍🤝‍🧑🏾", EmojiList.withTone("🧑‍🤝‍🧑", 4))
        assertEquals("🤝🏼", EmojiList.withTone("🤝", 2))
        assertEquals("👩🏽‍❤️‍💋‍👨🏽", EmojiList.withTone("👩‍❤️‍💋‍👨", 3))
        assertEquals("❤️", EmojiList.withTone("❤️", 3))
        assertEquals(listOf(0, 1, 5, 4), listOf("👍", "🕵🏻‍♀️", "✌🏿", "🧑🏾‍🤝‍🧑🏾").map(EmojiList::tone))
    }

    @Test
    fun holdingAnEmojiOffersItsTonesAndPeople() {
        assertEquals(listOf(listOf("👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿")), all.options("👍"))
        assertEquals(all.options("👍"), all.options("👍🏿"))
        assertEquals(listOf("🙋", "🙋‍♀️", "🙋‍♂️"), all.options("🙋🏽‍♂️").map { it.first() })
        assertEquals(listOf(6, 6, 6), all.options("🧑‍🎓").map { it.size })
        assertEquals(listOf("🧑🏿‍🎓", "👩🏿‍🎓", "👨🏿‍🎓"), all.options("👩‍🎓").map { it.last() })
        assertEquals(listOf("🏃‍➡️", "🏃‍♀️‍➡️", "🏃‍♂️‍➡️"), all.options("🏃‍➡️").map { it.first() })
        assertEquals(listOf(listOf("🧟", "🧟‍♀️", "🧟‍♂️")), all.options("🧟"))
        assertEquals(listOf(listOf("❤️")), all.options("❤️"))
        assertEquals(listOf(listOf("(^_^)")), all.options("(^_^)"))
        for (e in listOf("👍", "🙋🏽‍♂️", "👩‍🎓", "🧟", "✌🏿")) assertTrue(e, all.hasOptions(e))
        for (e in listOf("❤️", "🐶", "(^_^)")) assertFalse(e, all.hasOptions(e))
    }

    @Test
    fun oneChoiceCountsForAllEmoji() {
        val look = all.lookOf("🙇🏽‍♀️", EmojiLook())
        assertEquals(EmojiLook(3, EmojiPerson.WOMAN), look)
        assertEquals(
            listOf("👍🏽", "🙋🏽‍♀️", "👩🏽‍🎓", "👨🏽‍🎓", "🧟‍♀️", "👫🏽", "❤️", "🐶"),
            listOf("👍", "🙋", "🧑‍🎓", "👨‍🎓", "🧟", "👫", "❤️", "🐶").map { all.withLook(it, look) },
        )
        // An emoji only decides about what it has versions of.
        assertEquals(EmojiLook(5, EmojiPerson.WOMAN), all.lookOf("👍🏿", look))
        assertEquals(EmojiLook(3, EmojiPerson.MAN), all.lookOf("🧟‍♂️", look))
        assertEquals(EmojiLook(0, EmojiPerson.ANY), all.lookOf("🙇", look))
        assertEquals(look, all.lookOf("❤️", look))
    }

    @Test
    fun olderPhonesOnlyGetWhatTheyCanDraw() {
        // Without a picture for just a person, the woman and the man have their own places.
        val old = list { "\uD83E\uDDD1\u200D" !in it && EmojiList.tone(it) == 0 }
        val people = old.categories.single { it.icon == "👋" }.emoji
        assertTrue(people.containsAll(listOf("👩‍🎓", "👨‍🎓")) && "🧑‍🎓" !in people && "🙋‍♀️" !in people)
        assertEquals(listOf(listOf("👩‍🎓")), old.options("👩‍🎓"))
        assertEquals(listOf(listOf("👍")), old.options("👍"))
        assertFalse(old.hasOptions("👍"))
        assertEquals("👍", old.withLook("👍", EmojiLook(3)))
        assertEquals("🙋‍♀️", old.withLook("🙋", EmojiLook(3, EmojiPerson.WOMAN)))
    }
}
