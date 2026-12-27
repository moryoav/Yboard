package com.yboard.keyboard

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.PopupWindow
import com.yboard.keyboard.backup.PhoneBackup
import com.yboard.keyboard.keyboard.AskBar
import com.yboard.keyboard.keyboard.EmojiPanel
import com.yboard.keyboard.keyboard.KeyDef
import com.yboard.keyboard.keyboard.KeyType
import com.yboard.keyboard.keyboard.NewStickerPanel
import com.yboard.keyboard.keyboard.PackPanel
import com.yboard.keyboard.keyboard.StickerCell
import com.yboard.keyboard.keyboard.StickerPanel
import com.yboard.keyboard.keyboard.StickerSearchBar
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.settings.ToolbarShortcuts
import com.yboard.keyboard.stickers.PackCatalogue
import com.yboard.keyboard.stickers.PackOffer
import com.yboard.keyboard.stickers.StickerCodec
import com.yboard.keyboard.stickers.StickerMaker
import com.yboard.keyboard.stickers.StickerShare
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.stickers.WhatsAppStickers
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.voice.ApiKeyStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * The sticker screens of the real keyboard, used with a finger over a box that takes stickers. Nothing is ordered from
 * OpenAI: a stand-in draws the pictures. Needs a dedicated emulator without stickers and without an API key.
 */
internal class StickerChecks(instrumentation: Instrumentation) : ImeChecks(instrumentation) {
    private val context = instrumentation.targetContext
    /** What the stand-in was asked to draw. */
    private val painted = Collections.synchronizedList(ArrayList<String>())
    @Volatile private var paintingTakes = 300L
    @Volatile private var problem: String? = null

    private fun screen() = root().panelView as? StickerPanel
    private fun maker() = root().panelView as? NewStickerPanel
    private fun type(text: String) = onMain { text.forEach { ime.onKey(KeyDef(if (it == ' ') KeyType.SPACE else KeyType.CHAR, it.toString())) } }
    private fun openStickers() = onMain { if (screen() == null) ime.onToolbar(ToolbarShortcut.STICKER) }
    private fun tap(text: String) = touch(find { shown(text, root()) })
    private fun named(description: String) = views(root()).firstOrNull { it.isShown && it.contentDescription == description }
    private fun tapOn(description: String) = touch(find { named(description) })
    private fun says(text: String) = await("the message: $text", 5000) { shown(text, root()) != null }
    /** The stickers in sight. */
    private fun cells() = views(root()).filterIsInstance<StickerCell>().filter { it.isShown && it.drawable != null }.toList()
    private fun canSend() = shown("Send", root())?.isEnabled == true
    private fun part(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
    /** The box that opened over a sticker you hold. */
    private fun held(): View? = screen()?.let { part(part(it, "holdBox")!!, "popup") as PopupWindow? }?.contentView
    private fun holdFirst(button: String) {
        touch(find { cells().first() }, holdMs = hold)
        touch(find { held()?.let { shown(button, it) } })
    }

    private fun draw(seed: Int): ByteArray {
        val picture = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
        Canvas(picture).drawCircle(512f, 512f, 400f, Paint().apply { color = Color.HSVToColor(floatArrayOf(seed * 47f % 360, 0.6f, 0.9f)) })
        return ByteArrayOutputStream().also { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Takes the [steps] with a stand-in for OpenAI, and leaves nothing of them behind. */
    private fun withStandIn(steps: () -> String): String {
        Prefs.init(context)
        val saved = Prefs.current
        val file = context.getSharedPreferences("yboard", Context.MODE_PRIVATE)
        val lists = listOf("recent_stickers", "hidden_stickers", "whatsapp_folder").associateWith { file.getString(it, null) }
        val paint = StickerMaker.paint
        check(ApiKeyStore.get(context) == null && StickerStore.mine(context).isEmpty() && StickerStore.packs(context).isEmpty()) {
            "Use a dedicated emulator without an API key and without stickers"
        }
        file.edit().apply { lists.keys.forEach { remove(it) } }.commit()
        StickerMaker.paint = { _, text, _ ->
            painted.add(text)
            SystemClock.sleep(paintingTakes)
            problem?.let { error(it) }
            StickerCodec.encode(draw(painted.size))
        }
        onMain {
            Prefs.update { it.copy(language = "en", english = true, hebrew = true, autoCaps = false, learnWords = false, toolbar = true, toolbarShortcuts = ToolbarShortcuts()) }
        }
        try {
            return steps()
        } finally {
            StickerMaker.paint = paint
            ApiKeyStore.clear(context)
            StickerStore.mine(context).forEach { StickerStore.remove(context, it) }
            StickerStore.packs(context).forEach { StickerStore.remove(context, it.stickers.first()) }
            onMain { Prefs.update { saved } }
            file.edit().apply { lists.forEach { (name, value) -> putString(name, value) } }.commit()
            SystemClock.sleep(1000) // The process ends right after this, and settings are written in the background.
        }
    }

    /** What Android's own decoder and encoder make of a picture, and whether another app can read the file. */
    fun pictures(): String {
        val fixture = instrumentation.context.assets.open("stickers/coffee_test.webp").use { it.readBytes() }
        val png = ByteArrayOutputStream().also { BitmapFactory.decodeByteArray(fixture, 0, fixture.size).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val sticker = StickerStore.keep(context, StickerCodec.encode(png), "coffee")
        try {
            val file = checkNotNull(StickerStore.ready(context, sticker))
            check(file.length() <= StickerCodec.MAX_BYTES)
            val place = StickerShare.uri(context, file)
            check(context.contentResolver.getType(place) == StickerShare.MIME)
            val decoded = context.contentResolver.openInputStream(place).use { BitmapFactory.decodeStream(it) }
            check(decoded.width == 512 && decoded.height == 512 && Color.alpha(decoded.getPixel(0, 0)) == 0)
            val opaque = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
            val full = ByteArrayOutputStream().also { opaque.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            check(runCatching { StickerCodec.encode(full) }.exceptionOrNull() is IllegalArgumentException)
            check(runCatching { StickerCodec.encode(byteArrayOf(1, 2, 3)) }.isFailure)
            check(StickerCodec.fit(byteArrayOf(1, 2, 3)) == null && StickerCodec.fit(file.readBytes()).contentEquals(file.readBytes()))
            val fitted = checkNotNull(StickerCodec.fit(full))
            check(StickerCodec.preview(fitted, 512)?.width == 512 && StickerCodec.preview(fitted, 100)?.width == 128)
            check(StickerCodec.open(context.resources, fitted) != null && StickerCodec.open(context.resources, byteArrayOf(1)) == null)
            return "PNG to WebP, size, transparency, the address for other apps, opaque and broken pictures passed; ${file.length()} bytes"
        } finally {
            StickerStore.remove(context, sticker)
        }
    }

    /** Making, keeping, sending, finding and deleting stickers. Use airplane mode: a made-up key is saved for a while. */
    fun own() = withStandIn {
        launch("", stickers = true)
        openStickers()
        await("the screen without any text in the box") { screen()?.isLaidOut == true && named("Made by me") != null }
        tap("New sticker")
        says("Add your OpenAI key first: Yboard → OpenAI")
        ApiKeyStore.set(context, KEY)
        tap("New sticker")
        await("a box for the text") { root().searchBar is AskBar }
        type("A catt")
        onMain { ime.onKey(KeyDef(KeyType.BACKSPACE)) }
        await("letters in the keyboard's own box") { shown("A cat", root()) != null && text().isEmpty() }
        check(painted.isEmpty()) { "Something was ordered before it was asked for" }
        tap("Create")
        await("the finished sticker") { canSend() }
        tap("Send")
        await("a sticker in the chat, and the letters") { text() == STICKER && root().panelView == null && root().searchBar == null }

        // From the message in the box. You don't have to wait for it.
        launch("Happy birthday", stickers = true)
        openStickers()
        await("the one that was sent") { named("Recently used") != null && cells().size == 1 }
        paintingTakes = 1500
        tap("New sticker")
        await("the message as its text") { maker()?.text == "Happy birthday" && !canSend() }
        tapOn("Back")
        says("Your sticker is ready.")
        await("both of them, the new one first") { cells().size == 2 && StickerStore.mine(context).map { it.text } == listOf("Happy birthday", "A cat") }
        tap("New sticker")
        await("the version there is") { canSend() && cells().size == 1 }
        check(painted.size == 2) { "A version there is was ordered again" }
        paintingTakes = 300
        tap("Another version")
        await("another version") { canSend() && cells().size == 2 && painted.size == 3 }
        problem = "This artwork is too detailed for a sticker. Try again."
        tap("Another version")
        says(problem!!)
        problem = null
        tapOn("Change the text: Happy birthday")
        await("the text to change") { root().searchBar is AskBar && shown("Happy birthday", root()) != null }
        tapOn("Back")
        await("its versions again, and nothing was ordered") { canSend() && cells().size == 2 && painted.size == 4 }
        tapOn("Version 1")
        await("an older version") { canSend() }
        tap("Send")
        await("the older version in the chat") { text() == "Happy birthday$STICKER" && root().panelView == null }

        // The list. It stays open, also when the app starts its box again.
        openStickers()
        tapOn("Made by me")
        await("all of them") { cells().size == 3 }
        touch(find { cells().first() })
        await("one tap sends") { text() == "Happy birthday$STICKER$STICKER" }
        SystemClock.sleep(700)
        await("the screen stays") { screen() != null }
        val newest = StickerStore.mine(context).first()
        holdFirst("Delete")
        await("one less") { cells().size == 2 && held() == null && !StickerStore.file(context, newest).exists() }
        tapOn("Delete")
        await("the delete key") { text() == ("Happy birthday$STICKER$STICKER").dropLast(1) }
        tapOn("Emoji")
        await("the emoji screen") { root().panelView is EmojiPanel }
        tapOn("Stickers")
        await("back from the emoji") { screen() != null }

        // Finding them by the text they were made from.
        tapOn("Search stickers")
        await("the search") { root().searchBar is StickerSearchBar }
        type("birth")
        await("one for the word") { cells().size == 1 }
        onMain { ime.onKey(KeyDef(KeyType.ENTER)) }
        await("Enter shows them on the screen") { screen() != null && shown("“birth”", root()) != null && cells().size == 1 }
        tapOn("Search stickers")
        type("zzz")
        await("nothing for a word that isn't there") { shown("No stickers found", root()) != null && cells().isEmpty() }
        tapOn("Back")
        await("back to the stickers") { screen() != null }

        // Boxes that take none, and passwords.
        launch("Hello")
        openStickers()
        says(UNSUPPORTED)
        SystemClock.sleep(4500)
        touch(find { cells().first() })
        says(UNSUPPORTED)
        onMain { check(text() == "Hello") }
        launch("secret", 129, stickers = true)
        openStickers()
        tap("New sticker")
        await("a box instead of the password") { root().searchBar is AskBar && shown("What should the sticker show?", root()) != null }
        check(painted.none { "secret" in it } && painted.size == 4)
        "Opening without text, no key, own text, the message, leaving while it is made, versions, a failure, sending, deleting, the emoji key, the search, other boxes and passwords passed"
    }

    /** The real catalogue. Needs the internet. */
    fun packs() = withStandIn {
        @Suppress("UNCHECKED_CAST") fun offers() = (root().panelView as? PackPanel)?.let { part(it, "offers") as List<PackOffer> }.orEmpty()
        launch("", stickers = true)
        openStickers()
        tapOn("Add packs")
        val loading = await("the catalogue", 40_000) { offers().size > 20 }
        val cards = await("pictures of the packs", 30_000) { cells().size >= 10 }
        tap("Cats")
        await("packs with cats", 30_000) { offers().size > 100 && cells().size >= 10 }
        val title = offers().first().title
        tapOn("Add $title")
        val adding = await("the pack on the phone", 60_000) { StickerStore.packs(context).size == 1 && named("Open $title") != null }
        val pack = StickerStore.packs(context).single()
        check(pack.stickers.all { StickerStore.file(context, it).length() in 1..StickerCodec.MAX_BYTES })
        tapOn("Open $title")
        await("its page") { screen() != null && cells().size >= 5 }
        touch(find { cells().first() })
        await("a sticker of the pack in the chat") { text() == STICKER }
        tapOn("Search stickers")
        type(pack.title.take(5))
        await("its stickers by the title") { cells().size >= 5 }
        tapOn("Back")
        await("recently used") { cells().size == 1 }
        tapOn(pack.title)
        await("its page again") { cells().size >= 5 }
        holdFirst("Remove pack")
        await("no pack") { StickerStore.packs(context).isEmpty() && named(pack.title) == null }

        // From the search among your own stickers to the catalogue, with a Hebrew word.
        tapOn("Search stickers")
        type("חתול")
        tap("Look for packs")
        await("packs for a Hebrew word", 30_000) { offers().size > 100 && shown("“חתול”", root()) != null }
        val catalogue = PackCatalogue.load(context)
        var finding = 0L
        onMain { finding = SystemClock.elapsedRealtime(); PackCatalogue.find(catalogue, "חתולים מצחיקים"); finding = SystemClock.elapsedRealtime() - finding }
        val again = SystemClock.elapsedRealtime().let { PackCatalogue.load(context); SystemClock.elapsedRealtime() - it }
        "${catalogue.size} packs after $loading ms and $again ms from the cache, pictures after another $cards ms, “${pack.title}” with ${pack.stickers.size} stickers added in $adding ms, finding took $finding ms; topics, adding, sending, finding and removing passed"
    }

    /** The folder with WhatsApp's stickers, chosen on Android's own screen. Needs a stand-in for WhatsApp and its folder. */
    fun whatsApp() = withStandIn {
        launch("", stickers = true)
        openStickers()
        tapOn("From WhatsApp")
        tap("Choose folder")
        tapElsewhere("Use this folder")
        tapElsewhere("Allow")
        await("the stickers of the folder") { screen() != null && cells().size >= 5 }
        val first = cells().first().sticker!!
        check(WhatsAppStickers.all(context).none { StickerStore.read(context, it)!!.isEmpty() }) { "An empty file is shown" }
        touch(find { cells().first() })
        await("one of them in the chat") { text() == STICKER }
        check(StickerStore.file(context, first).readBytes().contentEquals(StickerStore.read(context, first))) { "The sticker was changed" }
        onMain { check(StickerStore.recent(context).single().path.startsWith("whatsapp/")) }
        holdFirst("Hide")
        await("hidden, also from the recent ones") { Prefs.hiddenStickers().size == 1 && StickerStore.recent(context).isEmpty() && held() == null }
        SystemClock.sleep(500)
        launch("", stickers = true)
        openStickers()
        tapOn("From WhatsApp")
        await("the others are still there") { cells().size >= 4 }
        val hidden = Prefs.hiddenStickers().single()
        onMain { check(cells().none { it.sticker?.path == "whatsapp/$hidden" }) }
        "Choosing the folder, empty files, sending unchanged and hiding passed; hidden: $hidden"
    }

    /** Opening the screen and a backup with [count] stickers of the largest size. */
    fun many(count: Int) = withStandIn {
        val large = Random(4).nextBytes(StickerCodec.MAX_BYTES - 5000)
        val picture = StickerCodec.encode(draw(1))
        // Pictures with a long tail: the decoder stops at their end.
        repeat(count) { StickerStore.keep(context, picture + large, "Sticker number $it") }
        launch("", stickers = true)
        openStickers()
        val opening = await("the stickers") { cells().size >= 10 }
        val place = File(context.cacheDir, "many.yboard")
        try {
            var started = SystemClock.elapsedRealtime()
            runBlocking(Dispatchers.Main) { PhoneBackup.prepare(context, PASSWORD); check(PhoneBackup.save(context, Uri.fromFile(place))) }
            val saving = SystemClock.elapsedRealtime() - started
            started = SystemClock.elapsedRealtime()
            val backup = runBlocking(Dispatchers.Default) { checkNotNull(PhoneBackup.read(context, Uri.fromFile(place)).open(PASSWORD)) }
            check(backup.stickers.size == count * 2) { "${backup.stickers.size} files" }
            "$count stickers: the screen after $opening ms, a backup of ${place.length() / 1_000_000} MB in $saving ms, read in ${SystemClock.elapsedRealtime() - started} ms, room for ${Runtime.getRuntime().maxMemory() / 1_000_000} MB"
        } finally {
            place.delete()
        }
    }

    /** Taps a button of another app, again as long as it is there: a busy app misses taps. */
    private fun tapElsewhere(text: String) {
        fun search(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? = when {
            node == null || node.text?.toString().equals(text, ignoreCase = true) && node.isVisibleToUser -> node
            else -> (0 until node.childCount).firstNotNullOfOrNull { search(node.getChild(it)) }
        }
        val deadline = SystemClock.elapsedRealtime() + 25_000
        var tapped = false
        while (SystemClock.elapsedRealtime() < deadline) {
            val button = search(instrumentation.uiAutomation.rootInActiveWindow)
            if (button == null && tapped) return
            if (button != null) {
                SystemClock.sleep(600) // it can still be on its way to its place
                val spot = Rect().also(button::getBoundsInScreen)
                touch(Pt(spot.exactCenterX(), spot.exactCenterY()))
                tapped = true
                SystemClock.sleep(1200)
            }
            SystemClock.sleep(250)
        }
        error("Another app ${if (tapped) "kept showing" else "never showed"} “$text”")
    }

    private companion object {
        const val KEY = "sk-test-not-a-real-key-0123456789"
        const val PASSWORD = "correct horse"
        /** What the box writes when a sticker came. */
        const val STICKER = "[image/webp 512x512]"
        const val UNSUPPORTED = "This app doesn't take stickers from keyboards."
    }
}
