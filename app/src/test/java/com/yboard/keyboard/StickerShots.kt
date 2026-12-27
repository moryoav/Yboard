package com.yboard.keyboard

import android.database.DataSetObserver
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.ListView
import android.widget.TextView
import androidx.core.view.children
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.ide.common.rendering.api.SessionParams
import com.android.resources.ScreenOrientation
import com.yboard.keyboard.keyboard.AskBar
import com.yboard.keyboard.keyboard.EmojiPanel
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.NewStickerPanel
import com.yboard.keyboard.keyboard.PackActions
import com.yboard.keyboard.keyboard.PackPanel
import com.yboard.keyboard.keyboard.StickerActions
import com.yboard.keyboard.keyboard.StickerCell
import com.yboard.keyboard.keyboard.StickerPanel
import com.yboard.keyboard.keyboard.StickerPictures
import com.yboard.keyboard.keyboard.StickerSearchBar
import com.yboard.keyboard.settings.ThemePresets
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.PackCatalogue
import com.yboard.keyboard.stickers.PackOffer
import com.yboard.keyboard.stickers.Sticker
import com.yboard.keyboard.stickers.StickerShelf
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.text.EmojiSearch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs
import kotlin.math.hypot

/** The sticker screens, with stickers drawn right here. */
class StickerShots {
    @get:Rule val folder = TemporaryFolder()
    @get:Rule val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6,
        theme = "android:Theme.Material.NoActionBar",
        renderingMode = SessionParams.RenderingMode.SHRINK,
    )

    @Before fun loadPicturesRightAway() { StickerPictures.rightAway = true }
    @After fun loadPicturesInTheBackground() { StickerPictures.rightAway = false }

    private val phone by lazy { PhoneWith(folder.newFolder(), folder.newFolder(), paparazzi.context) }

    /** A smiling face with an outline, as a PNG. Every [i] has its own color. */
    private fun face(i: Int): ByteArray {
        val size = 256
        val skin = Color.HSVToColor(floatArrayOf(i * 47f % 360, 0.5f, 0.95f))
        val dark = Color.rgb(50, 40, 60)
        val rows = ByteBuffer.allocate(size * (1 + size * 4))
        for (row in 0 until size) {
            rows.put(0) // not filtered
            for (column in 0 until size) {
                val x = (column + 0.5f) / size * 2 - 1
                val y = (row + 0.5f) / size * 2 - 1
                val color = when {
                    hypot(x, y) > 0.96f -> 0
                    hypot(x, y) > 0.84f -> Color.WHITE
                    hypot(abs(x) - 0.3f, (y + 0.2f) * 0.7f) < 0.1f -> dark
                    y > 0.15f && abs(hypot(x, y - 0.1f) - 0.42f) < 0.055f -> dark
                    else -> skin
                }
                rows.put(Color.red(color).toByte()).put(Color.green(color).toByte()).put(Color.blue(color).toByte()).put(Color.alpha(color).toByte())
            }
        }
        val pixels = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(rows.array()) } }.toByteArray()
        val header = ByteBuffer.allocate(13).putInt(size).putInt(size).put(8).put(6).array()
        fun part(name: String, content: ByteArray): ByteArray {
            val body = name.toByteArray() + content
            return ByteBuffer.allocate(body.size + 8).putInt(content.size).put(body).putInt(CRC32().apply { update(body) }.value.toInt()).array()
        }
        return byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10) + part("IHDR", header) + part("IDAT", pixels) + part("IEND", ByteArray(0))
    }

    private val shelf by lazy {
        listOf("Happy birthday Dana!", "running late", "coffee?", "good night", "חג שמח", "well done", "see you soon")
            .forEachIndexed { i, text -> StickerStore.keep(phone, face(i), text); Thread.sleep(2) }
        for ((n, title) in listOf("Happy cats", "Grumpy dogs").withIndex())
            StickerStore.addPack(phone, "pack$n", title, "Someone", List(12) { face(20 * (n + 1) + it) to listOf("😺", "❤️", "👍🏽")[it % 3] })
        StickerShelf(StickerStore.mine(phone), StickerStore.packs(phone), null)
    }

    private open inner class Actions(private val recent: List<Sticker> = emptyList()) : StickerActions, PackActions {
        override fun send(sticker: Sticker) = Unit
        override fun remove(sticker: Sticker) = Unit
        override fun recentStickers() = recent
        override fun searchStickers() = Unit
        override fun findPacks(query: String) = Unit
        override fun newSticker() = Unit
        override fun chooseWhatsAppFolder() = Unit
        override fun openEmoji() = Unit
        override fun openLetters() = Unit
        override fun backspace() = Unit
        override fun openStickers(tab: String) = Unit
        override fun searchPacks() = Unit
        override fun loadPacks() = Unit
        override fun addPack(offer: PackOffer) = Unit
        override fun preview(offer: PackOffer, number: Int): ByteArray? = if (number < offer.views) face(offer.views + number) else null
    }

    private fun all(view: View): List<View> = if (view is ViewGroup) listOf(view) + view.children.flatMap(::all) else listOf(view)
    private fun shot(s: YboardSettings, setup: (KeyboardRootView) -> Unit) = paparazzi.snapshot(paparazzi.board(s, setup))

    private fun stickers(s: YboardSettings, shelf: StickerShelf, tab: String, recent: List<Sticker> = emptyList()) = shot(s) { root ->
        val panel = StickerPanel(phone, Actions(recent))
        root.showPanel(panel, null)
        panel.show(shelf)
        if (tab.isNotEmpty()) panel.open(tab)
    }

    @Test fun stickersMadeByMe() = stickers(YboardSettings(theme = ThemePresets.dark), shelf, StickerPanel.MINE, shelf.mine.take(1))
    @Test fun stickersRecentInHebrew() =
        stickers(YboardSettings(theme = ThemePresets.light, language = "he"), shelf, "", shelf.packs[0].stickers.take(3) + shelf.mine.take(4))
    @Test fun stickersOfAPack() = stickers(YboardSettings(theme = ThemePresets.aurora, toolbar = false), shelf, "pack1")
    @Test fun stickersNoneMadeYet() = stickers(YboardSettings(), StickerShelf(emptyList(), emptyList(), null), "")
    @Test fun stickersWhatsAppFolderEmpty() =
        stickers(YboardSettings(theme = ThemePresets.light), StickerShelf(emptyList(), emptyList(), emptyList()), StickerPanel.WHATSAPP)
    @Test fun stickersFoundNothing() = shot(YboardSettings(theme = ThemePresets.ocean)) { root ->
        val panel = StickerPanel(phone, Actions())
        root.showPanel(panel, null)
        panel.show(shelf)
        panel.openFound("dinosaur", emptyList())
    }

    @Test fun stickersInLandscape() {
        paparazzi.unsafeUpdateConfig(DeviceConfig.PIXEL_6.copy(screenWidth = 2400, screenHeight = 1080, orientation = ScreenOrientation.LANDSCAPE))
        stickers(YboardSettings(theme = ThemePresets.dark), shelf, "pack0")
    }

    /** WhatsApp's stickers come in a moment later. What is replaced by then loses the tap that is just on it. */
    @Test fun whatYouTouchStaysWhenMoreStickersComeIn() {
        lateinit var panel: StickerPanel
        paparazzi.board(YboardSettings(haptics = false)) { root ->
            panel = StickerPanel(phone, Actions())
            root.showPanel(panel, null)
            panel.show(StickerShelf(shelf.mine, shelf.packs, emptyList(), reading = true))
        }
        fun tabs() = all(panel).filter { it.contentDescription in listOf("Made by me", "From WhatsApp", "Happy cats", "Grumpy dogs") }
        var filled = 0
        all(panel).filterIsInstance<ListView>().single().adapter.registerDataSetObserver(object : DataSetObserver() { override fun onChanged() { filled++ } })
        val before = tabs()
        panel.show(StickerShelf(shelf.mine, shelf.packs, listOf(Sticker("whatsapp/new.webp"))))
        assertEquals(4, before.size)
        assertEquals("the same tabs", before, tabs())
        assertEquals("the same rows", 0, filled)
        before.single { it.contentDescription == "From WhatsApp" }.performClick()
        assertEquals("the rows of the other tab", 1, filled)
        panel.show(StickerShelf(shelf.mine.drop(1), shelf.packs.drop(1), emptyList()))
        assertEquals("one pack less", 3, tabs().size)
        assertEquals("nothing here any more", 2, filled)
    }

    // ------------------------------------------------------- making a sticker

    private fun making(s: YboardSettings, text: String, setup: (NewStickerPanel) -> Unit) = shot(s) { root ->
        val panel = NewStickerPanel(phone, text, {}, {}, {}, {})
        root.showPanel(panel, null)
        setup(panel)
    }

    @Test fun newStickerWithVersions() = making(YboardSettings(theme = ThemePresets.dark), "Happy birthday Dana!") { it.show(shelf.mine.take(3), busy = false) }
    @Test fun newStickerInTheMaking() = making(YboardSettings(theme = ThemePresets.light), "Happy birthday Dana!") { it.show(emptyList(), busy = true) }
    @Test fun newStickerAnotherVersionInHebrew() =
        making(YboardSettings(theme = ThemePresets.ocean, language = "he"), "יום הולדת שמח לדנה, מזל טוב והמון אהבה מכולנו כאן במשרד ובבית!") {
            it.show(shelf.mine.take(1), busy = true)
        }
    @Test fun newStickerProblem() = making(YboardSettings(), "coffee?") {
        it.show(shelf.mine.take(2), busy = true)
        it.fail("The image model returned an opaque background. Try again or choose another GPT Image model.")
    }

    /** The one you asked for is shown when it is ready, but not when you are looking at another version by then. */
    @Test fun aFinishedStickerIsShownWhenYouWaitForIt() {
        val panel = NewStickerPanel(phone, "coffee?", {}, {}, {}, {})
        panel.applyTheme(YboardSettings(haptics = false))
        fun texts() = all(panel).filterIsInstance<TextView>()
        fun canSend() = texts().single { it.text == "Send" }.isEnabled
        fun canMakeAnother() = texts().single { it.text == "Another version" }.isEnabled
        panel.show(emptyList(), busy = true)
        assertEquals(false to false, canSend() to canMakeAnother())
        panel.show(shelf.mine.take(1), busy = false)
        assertEquals(true to true, canSend() to canMakeAnother())
        panel.show(shelf.mine.take(1), busy = true)
        assertEquals("the one you look at can be sent meanwhile", true to false, canSend() to canMakeAnother())
        panel.fail("No luck")
        assertEquals(false to true, canSend() to canMakeAnother())
        panel.show(shelf.mine.take(1), busy = false)
        assertEquals("the reason stays", 1, texts().count { it.text == "No luck" && it.visibility == View.VISIBLE })
    }

    // --------------------------------------------------------------- packs

    private val offers by lazy {
        PackCatalogue.parse(listOf("Bandit the Cat" to "Someone", "A pack with quite a long name that needs more room than there is" to "And a maker with a long name",
            "חתולים מצחיקים" to "מישהו", "Three stickers" to "").withIndex().joinToString(",", "[", "]") { (i, pack) ->
            """{"meta":{"id":"${"$i".repeat(32)}","key":"${"a".repeat(64)}","tags":["cat"],"totalviews":${40 - i * 12 - i / 3},"editorschoice":true},"manifest":{"title":"${pack.first}","author":"${pack.second}"}}"""
        }.reader())
    }

    private fun packs(s: YboardSettings, query: String = "", setup: (PackPanel) -> Unit) = shot(s) { root ->
        EmojiSearch.load(root.context)
        val panel = PackPanel(phone, Actions(), query)
        root.showPanel(panel, null)
        setup(panel)
    }

    @Test fun packPicks() = packs(YboardSettings(theme = ThemePresets.dark)) { it.show(offers); it.mark(setOf(offers[1].id), setOf(offers[0].id)) }
    @Test fun packsFoundInHebrew() = packs(YboardSettings(theme = ThemePresets.light, language = "he"), "חתול") { it.show(offers) }
    @Test fun packsLoading() = packs(YboardSettings()) {}
    @Test fun packsWithoutInternet() = packs(YboardSettings(theme = ThemePresets.light)) { it.fail("Couldn't load the packs. Check your internet connection.") }

    // ------------------------------------------------------- the box above the keys

    private fun searching(s: YboardSettings, query: String) = shot(s) { root ->
        EmojiSearch.load(root.context)
        val bar = StickerSearchBar(phone, shelf::search, {}, { _, _ -> }, {}, {})
        root.showSearchBar(bar)
        bar.text = query
    }

    @Test fun stickerSearch() = searching(YboardSettings(theme = ThemePresets.dark), "love")
    @Test fun stickerSearchHebrewNothing() = searching(YboardSettings(theme = ThemePresets.light, language = "he"), "דינוזאור")
    @Test fun stickerText() = shot(YboardSettings(theme = ThemePresets.dark)) { root ->
        val bar = AskBar(phone, forPacks = false, onDone = {}, onBack = {})
        root.showSearchBar(bar)
        bar.text = "A cat that needs coffee"
    }
    @Test fun packSearchEmpty() = shot(YboardSettings(theme = ThemePresets.light, language = "he")) { it.showSearchBar(AskBar(phone, forPacks = true, onDone = {}, onBack = {})) }

    @Test fun whatWasFoundStaysWhenMoreStickersComeIn() {
        var onThePhone = shelf
        val bar = StickerSearchBar(phone, { onThePhone.search(it) }, {}, { _, _ -> }, {}, {})
        fun cells() = all(bar).filterIsInstance<StickerCell>()
        bar.text = "happy"
        val before = cells()
        assertTrue("${before.size}", before.size > 12)
        onThePhone = StickerShelf(shelf.mine, shelf.packs, listOf(Sticker("whatsapp/new.webp")))
        bar.update()
        assertEquals("the same ones", before, cells())
        onThePhone = StickerShelf(shelf.mine, emptyList(), null)
        bar.update()
        assertEquals("only the one you made", 1, cells().size)
    }

    @Test fun lettersGoIntoTheBox() {
        val asked = ArrayList<String>()
        val bar = AskBar(phone, forPacks = false, onDone = { asked.add(it) }, onBack = {})
        bar.enter()
        bar.type(" ")
        for (letters in listOf("H", "i", " ", " ", "👍🏽", "ש")) bar.type(letters)
        assertEquals("Hi 👍🏽ש", bar.text)
        bar.delete()
        bar.delete()
        assertEquals("a whole emoji goes at once", "Hi ", bar.text)
        bar.enter()
        repeat(5) { bar.delete() }
        assertEquals("", bar.text)
        assertEquals(listOf("Hi"), asked)
    }

    @Test fun packStickersAreFoundByTheirEmoji() {
        EmojiSearch.load(paparazzi.context)
        for (word in listOf("love", "אהבה")) assertEquals(word, "❤️", shelf.search(word).first().emoji)
        for (word in listOf("thumbs up", "לייק")) assertEquals(word, "👍🏽", shelf.search(word).first().emoji)
        assertEquals("both packs", 8, shelf.search("love").size)
        assertEquals("the one you made comes first", "Happy birthday Dana!", shelf.search("happy").first().text)
        for ((hebrew, english) in listOf("חתולים" to "cat", "כלב" to "dog", "אהבה" to "love", "לב" to "heart", "יום הולדת" to "birthday", "דג" to "fish"))
            assertEquals(hebrew, english, EmojiSearch.inEnglish(hebrew).first())
        assertTrue("funny" in EmojiSearch.inEnglish("מצחיק"))
        assertTrue(EmojiSearch.inEnglish("cat").isEmpty() && EmojiSearch.inEnglish("קשקושבלבוש").isEmpty())
    }

    // ------------------------------------------------------------- messages

    @Test fun messageOverTheKeys() = shot(YboardSettings(theme = ThemePresets.dark)) { it.showMessage("Write your message first, then tap ✨") }
    @Test fun messageOverAScreen() = shot(YboardSettings(theme = ThemePresets.light)) { root ->
        EmojiSearch.load(root.context)
        root.showMessage("Add your OpenAI key first: Yboard → OpenAI")
        root.showPanel(EmojiPanel(root.context, {}, {}, {}, {}, {}, {}), null)
        root.showMessage("Couldn't add the pack. Check your internet connection and try again.")
    }
}
