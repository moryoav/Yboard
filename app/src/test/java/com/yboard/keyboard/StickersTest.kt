package com.yboard.keyboard

import android.content.Context
import android.content.ContextWrapper
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.stickers.PackCatalogue
import com.yboard.keyboard.stickers.PackTopic
import com.yboard.keyboard.stickers.Sticker
import com.yboard.keyboard.stickers.StickerPack
import com.yboard.keyboard.stickers.StickerShelf
import com.yboard.keyboard.stickers.StickerStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Base64

/** Only the two folders of an app. */
internal class PhoneWith(private val files: File, private val cache: File, base: Context? = null) : ContextWrapper(base) {
    override fun getFilesDir() = files
    override fun getCacheDir() = cache
    override fun getApplicationContext() = this
}

class StickersTest {
    @get:Rule val folder = TemporaryFolder()
    private val phone by lazy { newPhone() }
    private fun newPhone() = PhoneWith(folder.newFolder(), folder.newFolder())

    private fun Context.make(text: String) = StickerStore.keep(this, "picture of $text".toByteArray(), text).also { Thread.sleep(2) }
    private fun Context.pictures() = StickerStore.mine(this).map { StickerStore.read(this, it)!!.decodeToString() }

    // ------------------------------------------------------------ made by you

    @Test fun stickersYouMakeAreKeptWithTheirTextNewestFirst() {
        assertTrue(StickerStore.mine(phone).isEmpty())
        phone.make("happy birthday")
        phone.make("מזל טוב\nיואב 🎉")
        val mine = StickerStore.mine(phone)
        assertEquals(listOf("מזל טוב\nיואב 🎉", "happy birthday"), mine.map { it.text })
        assertEquals("picture of happy birthday", StickerStore.read(phone, mine[1])!!.decodeToString())
        assertEquals(StickerStore.Removal.DELETE, StickerStore.removalOf(mine[1]))
        StickerStore.remove(phone, mine[1])
        assertEquals(listOf("מזל טוב\nיואב 🎉"), StickerStore.mine(phone).map { it.text })
        assertNull(StickerStore.ready(phone, mine[1]))
    }

    @Test fun stickersOfTheLastDaysAreTakenOverOnce() {
        val day = 86_400_000L
        val cache = File(phone.cacheDir, "stickers").apply { mkdirs() }
        val old = File(cache, "a.webp").apply { writeText("sent on Monday"); setLastModified(System.currentTimeMillis() - 3 * day) }
        val new = File(cache, "b.webp").apply { writeText("sent just now"); setLastModified(System.currentTimeMillis() - 60_000) }
        File(cache, "half.tmp").writeText("not a sticker")
        assertEquals(listOf("sent just now", "sent on Monday"), phone.pictures())
        assertFalse("nobody needs it any more", old.exists())
        assertTrue("the chat may still be reading it", new.exists())
        assertEquals(listOf("sent just now", "sent on Monday"), phone.pictures())
        phone.make("new one")
        assertEquals(3, phone.pictures().size)
    }

    @Test fun aBackupBringsBackWhatIsMissingAndDeletesNothing() {
        phone.make("one")
        phone.make("two")
        val saved = StickerStore.export(phone)
        assertEquals(4, saved.size)
        val other = newPhone()
        other.make("three")
        StickerStore.restore(other, saved)
        StickerStore.restore(other, saved)
        assertEquals(setOf("one", "two", "three"), StickerStore.mine(other).map { it.text }.toSet())
        assertEquals(setOf("picture of one", "picture of two", "picture of three"), other.pictures().toSet())
        assertEquals(3, StickerStore.mine(other).size)
    }

    @Test fun aBackupCannotPutFilesAnywhereElse() {
        StickerStore.restore(phone, mapOf("../../evil.webp" to ByteArray(1), "x.webp" to ByteArray(1), "1800000000000-0123abcd.sh" to ByteArray(1)))
        assertTrue(StickerStore.mine(phone).isEmpty())
        assertEquals(listOf("stickers"), phone.filesDir.walk().filter { it != phone.filesDir }.map { it.name }.filter { it != "mine" }.toList())
    }

    // ----------------------------------------------------------------- packs

    @Test fun aPackIsAddedAndRemovedAsAWhole() {
        fun add(id: String, title: String) = StickerStore.addPack(phone, id, title, "someone", listOf("$title 1".toByteArray() to "😺", "$title 2".toByteArray() to ""))
        add("aa", "Cats"); Thread.sleep(2); add("bb", "Dogs")
        val packs = StickerStore.packs(phone)
        assertEquals(listOf("Dogs", "Cats"), packs.map { it.title })
        assertEquals(listOf("😺", ""), packs[1].stickers.map { it.emoji })
        assertEquals("Cats 2", StickerStore.read(phone, packs[1].stickers[1])!!.decodeToString())
        assertEquals(StickerStore.Removal.REMOVE_PACK, StickerStore.removalOf(packs[1].stickers[1]))
        StickerStore.remove(phone, packs[1].stickers[1])
        assertEquals(listOf("Dogs"), StickerStore.packs(phone).map { it.title })
        assertEquals("nothing is left in the cache", emptyList<String>(), phone.cacheDir.list()!!.toList())
        val shelf = StickerShelf(emptyList(), packs, null)
        assertEquals(listOf("Dogs"), shelf.without(packs[1].stickers[0]).packs.map { it.title })
    }

    @Test fun aShelfKnowsWhetherThereIsNews() {
        fun shelf(own: List<String> = listOf("a"), packed: List<String> = listOf("b"), whatsApp: List<String>? = listOf("c"), reading: Boolean = false) = StickerShelf(
            own.map(::Sticker), listOf(StickerPack("aa", "Cats", "", 1, packed.map(::Sticker))), whatsApp?.map(::Sticker), reading)
        assertTrue(shelf().isLike(shelf()))
        val others = listOf(null, shelf(own = listOf("a", "d")), shelf(packed = emptyList()), shelf(whatsApp = emptyList()), shelf(whatsApp = null), shelf(reading = true))
        assertTrue(others.none { shelf().isLike(it) })
    }

    private val catalogue get() = PackCatalogue.parse("""[
        ${offer(1, "Happy Cats", tags = "cat|cute", views = 10)},
        ${offer(2, "Catalan phrases", tags = "language", views = 900)},
        ${offer(3, "Grumpy", tags = "black cat", views = 500, more = ""","editorschoice":true""")},
        ${offer(4, "Moving cats", tags = "cat", views = 999, more = ""","animated":true""")},
        ${offer(5, "Cats for adults", tags = "cat", views = 999, more = ""","nsfw":true""")},
        ${offer(6, "Sexy cats", tags = "cat", views = 999)},
        ${offer(7, "חתולים", tags = "funny", views = 5)},
        ${offer(8, "Shalom", tags = "Hebrew|Cat", views = 6)},
        ${offer(9, "No WhatsApp", tags = "privacy", views = 4, more = ""","editorschoice":true""")},
        {"meta":{"id":"../../evil","key":"${"0".repeat(64)}"},"manifest":{"title":"Cat"}},
        {"manifest":{"title":"No author, no tags","author":null,"cover":{"id":3}},"meta":{"new":[{"a":1}],"id":"${"9".repeat(32)}","key":"${"0".repeat(64)}"}}
    ]""".reader())

    private fun offer(id: Int, title: String, tags: String, views: Int, more: String = "") =
        """{"meta":{"id":"${id.toString().repeat(32)}","key":"${"a".repeat(64)}","tags":[${tags.split('|').joinToString { "\"$it\"" }}],"totalviews":$views$more},"manifest":{"title":"$title","author":"Maker $id"}}"""

    @Test fun theCatalogueLeavesOutWhatDoesNotSuitAKeyboard() {
        assertEquals(listOf("Catalan phrases", "Grumpy", "Happy Cats", "Shalom", "חתולים", "No WhatsApp", "No author, no tags"), catalogue.map { it.title })
        assertEquals("", catalogue.last().author)
    }

    @Test fun packsAreFoundByWordsOfTheirTitleAndTags() {
        fun found(query: String) = PackCatalogue.find(catalogue, query).map { it.title }
        assertEquals(listOf("Grumpy", "Happy Cats", "Shalom", "Catalan phrases"), found("cat"))
        assertEquals(listOf("Happy Cats"), found("  CATS  happy "))
        assertEquals("חתולים", found("חתול").first())
        assertEquals(6, found("maker").size)
        assertEquals(emptyList<String>(), found("dog"))
        assertEquals(emptyList<String>(), found(" "))
    }

    @Test fun topicsShowTheMostViewedFirst() {
        fun of(topic: PackTopic) = PackCatalogue.topic(catalogue, topic).map { it.title }
        assertEquals(listOf("Grumpy"), of(PackTopic.PICKS))
        assertEquals(listOf("Shalom", "חתולים"), of(PackTopic.HEBREW))
        assertEquals("Catalan phrases", of(PackTopic.POPULAR).first())
        assertEquals(listOf("Happy Cats"), of(PackTopic.CUTE))
    }

    @Test fun aPackIsOpenedWithItsKey() {
        val pack = PackCatalogue.readContent(PackCatalogue.open(SAMPLE, SAMPLE_KEY))
        assertEquals("Test pack", pack.title)
        assertEquals("Yboard", pack.author)
        assertEquals(listOf(0 to "❤️", 300 to "😺", 0 to ""), pack.stickers)
    }

    @Test fun aDamagedPackIsRefused() {
        assertThrows(IOException::class.java) { PackCatalogue.open(SAMPLE, SAMPLE_KEY.reversed()) }
        for (at in listOf(0, 20, SAMPLE.size - 1)) {
            val bytes = SAMPLE.clone().also { it[at] = (it[at] + 1).toByte() }
            assertThrows(IOException::class.java) { PackCatalogue.open(bytes, SAMPLE_KEY) }
        }
        for (size in listOf(0, 10, 48, 60)) assertThrows(IOException::class.java) { PackCatalogue.open(SAMPLE.copyOf(size), SAMPLE_KEY) }
        for (bytes in listOf(byteArrayOf(10, 99, 1), byteArrayOf(10, -1), byteArrayOf(13, 1, 1, 1, 1)))
            assertThrows(IOException::class.java) { PackCatalogue.readContent(bytes) }
    }

    // ---------------------------------------------------------------- search

    @Test fun yourStickersAreFoundByTheirText() {
        for (text in listOf("Happy birthday Dana", "happy new year", "יום הולדת שמח")) phone.make(text)
        StickerStore.addPack(phone, "aa", "Happy dogs", "", listOf("1".toByteArray() to "", "2".toByteArray() to ""))
        val shelf = StickerShelf(StickerStore.mine(phone), StickerStore.packs(phone), null)
        assertEquals(listOf("happy new year", "Happy birthday Dana", "", ""), shelf.search("HAPPY").map { it.text })
        assertEquals(listOf("Happy birthday Dana"), shelf.search("dana happy").map { it.text })
        assertEquals(listOf("יום הולדת שמח"), shelf.search("הולדת").map { it.text })
        assertTrue(shelf.search(" ").isEmpty() && shelf.search("happy cat").isEmpty())
    }

    @Test fun withoutSavedSettingsNothingBreaks() {
        assertTrue(Prefs.recentStickers().isEmpty() && Prefs.hiddenStickers().isEmpty())
        assertTrue(StickerStore.recent(phone).isEmpty())
    }

    private companion object {
        /** Made for this test, in the format of Signal's packs and by another library. */
        const val SAMPLE_KEY = "0708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20212223242526"
        val SAMPLE: ByteArray = Base64.getDecoder().decode(
            "AAECAwQFBgcICQoLDA0OD5HbR8kNqJJlcE4leiwjDSN/psEMGkC0sHdXzfvvP/G/Aetk0TKP9Rxpuy1Sk6Ncy95boIlaJNK9TDsRfGuWhEwiSAwT7TpTmdFKSH/i1zgG/cE2OOfBGW3siFkrlXFP+w=="
        )
    }
}
