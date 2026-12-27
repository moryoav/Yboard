package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.Sticker
import com.yboard.keyboard.stickers.StickerCodec
import com.yboard.keyboard.stickers.StickerShelf
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.stickers.WhatsAppStickers
import kotlin.math.max

/** Everything on the keyboard that has to do with stickers. */
internal interface StickerScreen

/** What the sticker screen asks for. */
internal interface StickerActions {
    fun send(sticker: Sticker)
    fun remove(sticker: Sticker)
    fun recentStickers(): List<Sticker>
    fun searchStickers()
    fun findPacks(query: String = "")
    fun newSticker()
    fun chooseWhatsAppFolder()
    fun openEmoji()
    fun openLetters()
    fun backspace()
}

/** The stickers on this phone, with a tab for each kind. A tap sends one. Holding it shows it large, with a way to remove it. */
@SuppressLint("ViewConstructor")
internal class StickerPanel(context: Context, private val actions: StickerActions) :
    PickerPanel(context, actions::backspace, actions::openLetters, actions::searchStickers), StickerScreen {

    /** A tab and its stickers. It shows a symbol, the icon of an app or a sticker. */
    private class Page(
        val key: String, val title: String, val stickers: List<Sticker>,
        val symbol: Int = 0, val app: Drawable? = null, val cover: Sticker? = null,
    )
    private class Note(val text: String, val button: String = "", val action: () -> Unit = {})

    private val tabRow = LinearLayout(context)
    private val tabScroll = HorizontalScrollView(context)
    private val plus = iconButton(R.drawable.ic_add, 8f)
    private val emoji = iconButton(R.drawable.ic_emoji, 9f)
    private val newKey = LinearLayout(context)
    private val newIcon = iconButton(R.drawable.ic_sparkle, 0f)
    private val newLabel = TextView(context)
    private val noteView = LinearLayout(context)
    private val noteText = TextView(context)
    private val noteButton = TextView(context)
    private val pictures = StickerPictures(context, dip(66f))
    private val holdBox = HoldBox(this)
    private val whatsAppIcon = WhatsAppStickers.icon(context)

    private var shelf: StickerShelf? = null
    private var pages: List<Page> = emptyList()
    /** What a search found. It has no tab of its own. */
    private var found: Page? = null
    private var current = ""
    private var columns = MIN_COLUMNS
    private var rowWidth = 0
    /** What the tabs and the list were filled with last. They stay when it is the same, or a tap on them could get lost. */
    private var tabsHave: List<String> = emptyList()
    private var listHas: List<String> = emptyList()
    private val page get() = if (current == FOUND) found else pages.firstOrNull { it.key == current }

    /** The title of the page, then its rows of stickers. */
    private val adapter = object : BaseAdapter() {
        override fun getCount() = page?.stickers?.takeIf { it.isNotEmpty() }?.let { 1 + (it.size + columns - 1) / columns } ?: 0
        override fun getItem(position: Int) = position
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (position == 0) 0 else 1
        override fun areAllItemsEnabled() = true  // or the tabs do nothing after a click with a mouse
        override fun isEnabled(position: Int) = false  // the stickers are tapped, not the rows

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val page = page
            if (position == 0) return (convertView as? TextView ?: newTitle()).apply {
                text = page?.title
                setTextColor(ThemeRender.withAlpha(settings.theme.textColor, 0.65f))
            }
            val row = convertView as? LinearLayout ?: newRow()
            for (i in 0 until row.childCount) {
                val cell = row.getChildAt(i) as StickerCell
                val sticker = page?.stickers?.getOrNull((position - 1) * columns + i)
                cell.sticker = sticker
                cell.visibility = if (sticker == null) View.INVISIBLE else View.VISIBLE
                if (sticker == null) { pictures.clear(cell); continue }
                pictures.show(cell, sticker)
                cell.contentDescription = nameOf(sticker)
            }
            return row
        }
    }

    init {
        tabScroll.isHorizontalScrollBarEnabled = false
        tabScroll.addView(tabRow)
        plus.setOnClickListener { feedback.keyDown(null, settings); actions.findPacks() }
        tabs.addView(searchButton, LayoutParams(dip(46f), dip(38f)))
        tabs.addView(tabScroll, LayoutParams(0, dip(38f), 1f))
        tabs.addView(plus, LayoutParams(dip(46f), dip(38f)))
        list.adapter = adapter

        noteView.orientation = VERTICAL
        noteView.gravity = Gravity.CENTER
        noteView.setPadding(dip(24f), 0, dip(24f), 0)
        noteView.visibility = View.GONE
        noteText.gravity = Gravity.CENTER
        noteText.sp(14f)
        noteView.addView(noteText)
        noteButton.gravity = Gravity.CENTER
        noteButton.sp(14f)
        noteButton.setPadding(dip(18f), 0, dip(18f), 0)
        noteView.addView(noteButton, LayoutParams(LayoutParams.WRAP_CONTENT, dip(38f)).apply { topMargin = dip(10f) })
        addView(noteView, indexOfChild(list) + 1, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        newKey.gravity = Gravity.CENTER
        newLabel.dpSize(15f)
        newLabel.typeface = Fonts.medium(context)
        newKey.addView(newIcon, LayoutParams(dip(18f), dip(18f)).apply { rightMargin = dip(8f) })
        newKey.addView(newLabel)
        press(emoji, null, actions::openEmoji)
        press(newKey, null, actions::newSticker)
        fillKeys(emoji to 1.2f, newKey to 5.5f)
    }

    private fun newRow() = LinearLayout(context).apply {
        repeat(columns) {
            val cell = StickerCell(context)
            cell.style(settings)
            cell.setOnClickListener { cell.sticker?.let { feedback.keyDown(null, settings); actions.send(it) } }
            cell.setOnLongClickListener { hold(cell) }
            addView(cell, LayoutParams(0, rowWidth / columns * 19 / 20, 1f))
        }
    }

    /** For a screen reader. */
    private fun nameOf(sticker: Sticker) = listOf(sticker.text, sticker.emoji).firstOrNull { it.isNotBlank() } ?: settings.say("Sticker", "מדבקה")

    // ---------------------------------------------------------------- pages

    /** Shows what is on the phone now. The page and the place in it stay, as far as they are still there. */
    fun show(shelf: StickerShelf) {
        this.shelf = shelf
        val known = (shelf.mine + shelf.packs.flatMap { it.stickers }).associateBy { it.path }
        found = found?.let { Page(FOUND, it.title, it.stickers.filter { sticker -> sticker.path in known }) }
        val recent = actions.recentStickers().map { known[it.path] ?: it }
        pages = buildList {
            if (recent.isNotEmpty()) add(Page(RECENT, settings.say("Recently used", "בשימוש לאחרונה"), recent, R.drawable.ic_history))
            add(Page(MINE, settings.say("Made by me", "שיצרתי"), shelf.mine, R.drawable.ic_sparkle))
            if (whatsAppIcon != null || shelf.whatsApp != null)
                add(Page(WHATSAPP, settings.say("From WhatsApp", "מוואטסאפ"), shelf.whatsApp.orEmpty(), R.drawable.ic_image, whatsAppIcon))
            shelf.packs.forEach { add(Page(it.id, it.title, it.stickers, cover = it.stickers.firstOrNull())) }
        }
        if (page == null) current = pages.first().key
        render()
    }

    fun open(key: String) {
        current = key
        // Stickers used since the screen was opened come first only now: the list doesn't move while you pick.
        shelf?.let(::show)
        list.smoothScrollBy(0, 0)  // ends a fling
        list.setSelection(0)
    }

    fun openFound(query: String, stickers: List<Sticker>) {
        found = Page(FOUND, "“$query”", stickers)
        open(FOUND)
    }

    private fun render() {
        val page = page ?: return
        fillTabs()
        val note = noteFor(page)
        list.visibility = if (note == null) View.VISIBLE else View.GONE
        noteView.visibility = if (note == null) View.GONE else View.VISIBLE
        note?.let {
            noteText.text = it.text
            noteButton.text = it.button
            noteButton.visibility = if (it.button.isEmpty()) View.GONE else View.VISIBLE
            noteButton.setOnClickListener { _ -> feedback.keyDown(null, settings); it.action() }
        }
        val content = page.stickers.map { it.path } + page.title
        if (content != listHas) { listHas = content; adapter.notifyDataSetChanged() }
    }

    private fun noteFor(page: Page): Note? = when {
        page.stickers.isNotEmpty() -> null
        page.key == MINE -> Note(settings.say(
            "Stickers you make are kept here. New sticker turns your message into one.",
            "כאן נשמרות המדבקות שיצרתם. מדבקה חדשה הופכת את ההודעה שלכם למדבקה.",
        ))
        page.key == WHATSAPP && shelf?.whatsApp == null -> Note(
            settings.say(
                "See the stickers people sent you on WhatsApp here. On the next screen, tap Use this folder, then Allow. They stay on your phone.",
                "כאן אפשר לראות את המדבקות שקיבלתם בוואטסאפ. במסך הבא אשרו את התיקייה שנפתחת. הן נשארות בטלפון שלכם.",
            ),
            settings.say("Choose folder", "בחירת תיקייה"), actions::chooseWhatsAppFolder,
        )
        page.key == WHATSAPP && shelf?.reading == true -> Note(settings.say("Looking for stickers…", "מחפש מדבקות…"))
        page.key == WHATSAPP -> Note(
            settings.say("There are no stickers in this folder.", "אין מדבקות בתיקייה הזאת."),
            settings.say("Choose another folder", "בחירת תיקייה אחרת"), actions::chooseWhatsAppFolder,
        )
        page.key == FOUND -> Note(
            settings.say("No stickers found.", "לא נמצאו מדבקות."),
            settings.say("Look for packs", "חיפוש חבילות"),
        ) { actions.findPacks(page.title.trim('“', '”')) }
        else -> Note(settings.say("This pack is empty.", "החבילה ריקה."))
    }

    private fun newTab(page: Page) = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        val gap = if (page.cover != null) 3f else 8f
        setPadding(dip(8f), dip(gap), dip(8f), dip(gap))
        when {
            page.cover != null -> pictures.show(this, page.cover)
            page.app != null -> setImageDrawable(page.app)
            else -> setImageResource(page.symbol)
        }
        setOnClickListener { feedback.keyDown(null, settings); open(page.key) }
    }

    private fun fillTabs() {
        val content = pages.map { it.key + it.cover?.path }
        if (content != tabsHave) {
            tabsHave = content
            tabRow.removeAllViews()
            pages.forEach { tabRow.addView(newTab(it), LayoutParams(dip(46f), dip(38f)).apply { leftMargin = dip(1f) }) }
        }
        pages.forEachIndexed { i, page ->
            val tab = tabRow.getChildAt(i) as ImageView
            val active = page.key == current
            tab.contentDescription = page.title
            tab.background = tabFill(active)
            if (page.cover == null && page.app == null) {
                tab.imageTintList = ColorStateList.valueOf(settings.theme.textColor)
                tab.alpha = if (active) 1f else 0.7f
            }
        }
        // Keeps the tab you are on in sight.
        val index = pages.indexOfFirst { it.key == current }
        if (index >= 0) tabScroll.post {
            val left = index * dip(47f)
            if (left < tabScroll.scrollX || left + dip(47f) > tabScroll.scrollX + tabScroll.width) tabScroll.scrollTo(left - tabScroll.width / 2, 0)
        }
    }

    /** Not in onMeasure: beside the navigation buttons Android first measures a keyboard for the whole screen, every time. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == rowWidth) return
        rowWidth = w
        columns = max(MIN_COLUMNS, w / dip(84f))
        list.adapter = adapter  // new rows for the new number of cells
    }

    // -------------------------------------------------------------- holding one

    private fun hold(cell: StickerCell): Boolean {
        val sticker = cell.sticker ?: return false
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = floating(settings)
            setPadding(dip(12f), dip(12f), dip(12f), dip(14f))
        }
        val picture = ImageView(context)
        StickerStore.read(context, sticker)?.let { picture.setImageDrawable(StickerCodec.open(resources, it)) }
        card.addView(picture, LayoutParams(dip(180f), dip(180f)))
        val removal = StickerStore.removalOf(sticker)
        val about = if (removal == StickerStore.Removal.REMOVE_PACK) shelf?.packs?.firstOrNull { sticker in it.stickers }?.title else sticker.text
        if (!about.isNullOrBlank()) card.addView(TextView(context).apply {
            text = about
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            sp(13f)
            setTextColor(ThemeRender.withAlpha(settings.theme.textColor, 0.75f))
        }, LayoutParams(dip(180f), LayoutParams.WRAP_CONTENT).apply { topMargin = dip(6f) })
        val button = TextView(context).apply {
            text = when (removal) {
                StickerStore.Removal.DELETE -> settings.say("Delete", "מחיקה")
                StickerStore.Removal.REMOVE_PACK -> settings.say("Remove pack", "הסרת החבילה")
                StickerStore.Removal.HIDE -> settings.say("Hide", "הסתרה")
            }
            gravity = Gravity.CENTER
            sp(14f)
            setTextColor(settings.theme.textColor)
            background = lit(ThemeRender.withAlpha(settings.theme.textColor, 0.1f), settings.theme.textColor, dip(19f).toFloat())
            setOnClickListener { feedback.keyDown(null, settings); holdBox.close(); actions.remove(sticker) }
        }
        card.addView(button, LayoutParams(dip(180f), dip(38f)).apply { topMargin = dip(10f) })
        if (!holdBox.open(cell, card)) return false
        feedback.keyDown(null, settings)
        cell.parent.requestDisallowInterceptTouchEvent(true)  // a finger that slides away doesn't scroll the list
        return true
    }

    override fun applyTheme(s: YboardSettings) {
        super.applyTheme(s)
        val t = s.theme
        emoji.styleKey(s, functional = true)
        emoji.contentDescription = s.say("Emoji", "אימוג'י")
        newKey.styleAccentKey(s)
        newKey.contentDescription = s.say("New sticker", "מדבקה חדשה")
        newLabel.text = newKey.contentDescription
        newLabel.setTextColor(t.accentTextColor)
        newIcon.imageTintList = ColorStateList.valueOf(t.accentTextColor)
        plus.styleRound(s, s.say("Add packs", "הוספת חבילות"))
        searchButton.contentDescription = s.say("Search stickers", "חיפוש מדבקות")
        noteText.setTextColor(ThemeRender.withAlpha(t.textColor, 0.75f))
        noteButton.setTextColor(t.textColor)
        noteButton.background = lit(keyFill(t, true), t.textColor, dip(19f).toFloat())
        list.adapter = adapter  // new rows in the new colors
        shelf?.let(::show)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) holdBox.close()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        holdBox.close()
        pictures.forget()
    }

    companion object {
        /** The tabs that are not packs. A pack's tab has the id of the pack. */
        const val RECENT = "recent"
        const val MINE = "mine"
        const val WHATSAPP = "whatsapp"
        private const val FOUND = "found"
        private const val MIN_COLUMNS = 5
    }
}
