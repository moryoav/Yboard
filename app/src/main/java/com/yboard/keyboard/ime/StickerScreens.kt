package com.yboard.keyboard.ime

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.yboard.keyboard.keyboard.AskBar
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.NewStickerPanel
import com.yboard.keyboard.keyboard.PackActions
import com.yboard.keyboard.keyboard.PackPanel
import com.yboard.keyboard.keyboard.StickerActions
import com.yboard.keyboard.keyboard.StickerPanel
import com.yboard.keyboard.keyboard.StickerScreen
import com.yboard.keyboard.keyboard.StickerSearchBar
import com.yboard.keyboard.keyboard.TypeBar
import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.PackCatalogue
import com.yboard.keyboard.stickers.PackOffer
import com.yboard.keyboard.stickers.Sticker
import com.yboard.keyboard.stickers.StickerMaker
import com.yboard.keyboard.stickers.StickerShare
import com.yboard.keyboard.stickers.StickerShelf
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.stickers.WhatsAppStickers
import com.yboard.keyboard.ui.StickerFolderActivity
import com.yboard.keyboard.voice.ApiKeyStore
import java.io.File
import java.util.concurrent.Executors

/** The sticker screens of the keyboard: which one is open, and what a tap in it does. */
internal class StickerScreens(private val context: Context, private val host: Host) : StickerActions, PackActions {

    interface Host {
        val root: KeyboardRootView?
        val settings: YboardSettings
        /** Whether the app you type in takes stickers. */
        val takesStickers: Boolean
        /** The text you selected in the app, else all that is in the box. Empty when there is none, or it is a password. */
        fun messageText(): String
        fun send(file: File): StickerShare.Result
        fun showPanel(panel: View)
        fun openBar(bar: TypeBar)
        /** Back to the letters. */
        fun closeScreens()
        fun openEmoji()
        fun backspace()
        fun tell(message: String)
    }

    private val main = Handler(Looper.getMainLooper())
    /** Reads what is on the phone. */
    private val reader = Executors.newSingleThreadExecutor()
    /** Loads the catalogue and packs. */
    private val loader = Executors.newSingleThreadExecutor()
    /** As it was read last, so that the screen opens with it. */
    private var shelf: StickerShelf? = null
    private var catalogue: List<PackOffer>? = null
    private val adding = HashSet<String>()
    /** When you left to choose WhatsApp's folder, until you are back. */
    private var choosingSince = 0L

    init { StickerMaker.onDone = ::onMade }

    fun destroy() {
        StickerMaker.onDone = { _, _ -> }
        reader.shutdown()
        loader.shutdownNow()
    }

    val isOpen get() = host.root?.let { it.panelView is StickerScreen || it.searchBar is StickerScreen } == true

    // -------------------------------------------------------- the stickers

    override fun openStickers(tab: String) {
        val screen = StickerPanel(context, this)
        host.showPanel(screen)
        shelf?.let(screen::show)
        if (tab.isNotEmpty()) screen.open(tab)
        read()
        if (!host.takesStickers) host.tell(UNSUPPORTED)
    }

    /** Reads the stickers again. WhatsApp's come a moment later: there can be thousands. */
    private fun read() = reader.execute {
        val chosen = WhatsAppStickers.isChosen(context)
        val mine = StickerStore.mine(context)
        val packs = StickerStore.packs(context)
        main.post {
            val before = shelf?.whatsApp
            found(StickerShelf(mine, packs, if (chosen) before.orEmpty() else null, reading = chosen && before == null))
        }
        if (chosen) WhatsAppStickers.all(context).let { all ->
            main.post { shelf?.let { found(StickerShelf(it.mine, it.packs, all)) } } // you may have deleted some of the others meanwhile
        }
    }

    /**
     * Without news nothing is drawn again: a view that is replaced under your finger loses the tap. The screen of a new
     * sticker always hears about it, or it could wait for one that is there already.
     */
    private fun found(new: StickerShelf) { if (!new.isLike(shelf) || host.root?.panelView is NewStickerPanel) show(new) }

    private fun show(new: StickerShelf) {
        shelf = new
        val ids = new.packs.map { it.id }.toSet()
        adding.removeAll(ids)
        when (val screen = host.root?.panelView) {
            is StickerPanel -> screen.show(new)
            is PackPanel -> screen.mark(ids, adding)
            is NewStickerPanel -> screen.show(versionsOf(screen.text), StickerMaker.isBusy(screen.text))
        }
        (host.root?.searchBar as? StickerSearchBar)?.update()
    }

    override fun recentStickers() = StickerStore.recent(context)

    override fun send(sticker: Sticker) { sent(sticker) }

    private fun sent(sticker: Sticker): Boolean {
        val file = try {
            StickerStore.ready(context, sticker)
        } catch (error: IllegalStateException) {
            host.tell(error.message.orEmpty())
            return false
        }
        val result = file?.let(host::send)
        if (result == StickerShare.Result.ACCEPTED) StickerStore.sent(context, sticker) else host.tell(when (result) {
            null -> "This sticker isn't on your phone any more."
            StickerShare.Result.UNSUPPORTED -> UNSUPPORTED
            else -> "The app didn't take the sticker. Try again."
        })
        return result == StickerShare.Result.ACCEPTED
    }

    override fun remove(sticker: Sticker) {
        StickerStore.remove(context, sticker)
        shelf?.let { show(it.without(sticker)) }
    }

    override fun searchStickers() = host.openBar(StickerSearchBar(
        context,
        find = { query -> shelf?.search(query).orEmpty() },
        onPick = ::send,
        onAll = { query, found -> openStickers(); (host.root?.panelView as? StickerPanel)?.openFound(query, found) },
        onPacks = ::findPacks,
        onBack = { openStickers() },
    ))

    override fun openEmoji() = host.openEmoji()
    override fun openLetters() = host.closeScreens()
    override fun backspace() = host.backspace()

    // ------------------------------------------------------------ WhatsApp

    override fun chooseWhatsAppFolder() {
        choosingSince = SystemClock.elapsedRealtime()
        context.startActivity(Intent(context, StickerFolderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The keyboard opens in an app again. Right after choosing the folder, you come back to where you were. */
    fun onKeyboardOpened() {
        val finished = StickerFolderActivity.finishedAt
        if (choosingSince == 0L || finished < choosingSince) return
        choosingSince = 0L
        if (SystemClock.elapsedRealtime() - finished < 30_000) openStickers(StickerPanel.WHATSAPP)
    }

    // ------------------------------------------------------- making a sticker

    private fun versionsOf(text: String) = (shelf?.mine ?: StickerStore.mine(context)).filter { it.text == text }

    /** From your message. Without one, you say what the sticker should show. */
    override fun newSticker() {
        val text = host.messageText().trim()
        when {
            text.length > MAX_TEXT -> host.tell("That's long. Select up to 1,500 characters to turn into a sticker.")
            text.isNotEmpty() -> make(text)
            ApiKeyStore.get(context) == null -> host.tell(NO_KEY)
            else -> askForText("")
        }
    }

    /** Back leads to the versions of [text] when you came from there. Nothing is ordered on the way. */
    private fun askForText(text: String) {
        val bar = AskBar(context, forPacks = false, onDone = ::make, onBack = {
            val hasVersions = text.isNotEmpty() && (versionsOf(text).isNotEmpty() || StickerMaker.isBusy(text))
            if (hasVersions) showVersions(text) else openStickers(StickerPanel.MINE)
        })
        host.openBar(bar)
        bar.text = text
    }

    /** Shows the versions there are of a sticker. Only when there is none yet, one is made right away. */
    private fun make(text: String) {
        if (text.length > MAX_TEXT) { host.tell("That's long. Use up to 1,500 characters."); return }
        if (versionsOf(text).isEmpty() && !order(text)) { host.tell(NO_KEY); return }
        showVersions(text)
    }

    private fun showVersions(text: String) {
        val screen = NewStickerPanel(
            context, text,
            onBack = { openStickers(StickerPanel.MINE) },
            onEdit = { askForText(text) },
            onAnother = { another(text) },
            onSend = { if (sent(it)) host.closeScreens() },
        )
        host.showPanel(screen)
        screen.show(versionsOf(text), StickerMaker.isBusy(text))
    }

    private fun another(text: String) {
        val screen = host.root?.panelView as? NewStickerPanel ?: return
        if (order(text)) screen.show(versionsOf(text), busy = true) else screen.fail(NO_KEY)
    }

    /** Has a sticker made from [text], which costs money. False without a key. */
    private fun order(text: String): Boolean {
        val key = ApiKeyStore.get(context) ?: return false
        StickerMaker.make(context, key, text, host.settings.aiModels[AiFeature.STICKER])
        return true
    }

    private fun onMade(text: String, problem: String?) {
        val screen = host.root?.panelView as? NewStickerPanel
        when {
            screen?.text != text -> host.tell(problem ?: "Your sticker is ready.")
            problem != null -> screen.fail(problem)
        }
        read()
    }

    // --------------------------------------------------------------- packs

    override fun findPacks(query: String) {
        host.showPanel(PackPanel(context, this, query))
        shelf?.let(::show)
        loadPacks()
    }

    override fun searchPacks() = host.openBar(AskBar(context, forPacks = true, onDone = ::findPacks, onBack = { findPacks() }))

    override fun loadPacks() {
        catalogue?.let { (host.root?.panelView as? PackPanel)?.show(it); return }
        loader.execute {
            val offers = try { PackCatalogue.load(context) } catch (_: Exception) { null }
            main.post {
                catalogue = offers
                val screen = host.root?.panelView as? PackPanel ?: return@post
                if (offers != null) screen.show(offers) else screen.fail("Couldn't load the packs. Check your internet connection.")
            }
        }
    }

    override fun preview(offer: PackOffer, number: Int): ByteArray? =
        offer.content(context).stickers.getOrNull(number)?.let { PackCatalogue.sticker(context, offer, it.first) }

    override fun addPack(offer: PackOffer) {
        if (!adding.add(offer.id)) return
        shelf?.let(::show)
        loader.execute {
            val problem = try {
                PackCatalogue.add(context, offer)
                null
            } catch (error: IllegalStateException) {
                error.message
            } catch (_: Exception) {
                "Couldn't add the pack. Check your internet connection and try again."
            }
            main.post {
                if (problem != null) { adding.remove(offer.id); host.tell(problem); shelf?.let(::show) } else read()
            }
        }
    }

    private companion object {
        const val MAX_TEXT = 1500
        const val NO_KEY = "Add your OpenAI key first: Yboard → OpenAI"
        const val UNSUPPORTED = "This app doesn't take stickers from keyboards."
    }
}
