package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.PackCatalogue
import com.yboard.keyboard.stickers.PackOffer
import com.yboard.keyboard.stickers.PackTopic

/** What the screen with packs asks for. */
internal interface PackActions {
    fun openStickers(tab: String = "")
    fun searchPacks()
    fun loadPacks()
    fun addPack(offer: PackOffer)
    /** The first, second, ... sticker of a pack, or null when it has no more. Can take a while. */
    fun preview(offer: PackOffer, number: Int): ByteArray?
}

/**
 * The free catalogue of packs. It has topics to look through, or shows what was found for [query]. Each pack has
 * a few of its stickers and a plus to add it.
 */
@SuppressLint("ViewConstructor")
internal class PackPanel(context: Context, private val actions: PackActions, private val query: String) :
    LinearLayout(context), ThemedPanel, StickerScreen {

    override val coversBar get() = true

    private var settings = Prefs.current
    private val feedback = Feedback(context)
    private val top = LinearLayout(context)
    private val back = BackRow(context, feedback) { actions.openStickers() }
    private val searchButton = iconButton(R.drawable.ic_search, 8f)
    private val topicScroll = HorizontalScrollView(context)
    private val topicRow = LinearLayout(context)
    private val list = ListView(context)
    private val noteView = LinearLayout(context)
    private val progress = ProgressBar(context)
    private val noteText = TextView(context)
    private val noteButton = TextView(context)
    private val pictures = StickerPictures(context, dip(58f), StickerPictures.internet)

    private var catalogue: List<PackOffer>? = null
    private var problem: String? = null
    private var added: Set<String> = emptySet()
    private var adding: Set<String> = emptySet()
    private var topic = PackTopic.PICKS
    private var offers: List<PackOffer> = emptyList()
    private var previews = MIN_PREVIEWS

    private val adapter = object : BaseAdapter() {
        override fun getCount() = offers.size
        override fun getItem(position: Int) = offers[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun areAllItemsEnabled() = true
        override fun isEnabled(position: Int) = false
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (convertView as? Card ?: Card()).also { it.show(offers[position]) }
    }

    init {
        orientation = VERTICAL
        top.addView(back, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        searchButton.setOnClickListener { feedback.keyDown(null, settings); actions.searchPacks() }
        top.gravity = Gravity.CENTER_VERTICAL
        top.addView(searchButton, LayoutParams(dip(40f), dip(40f)).apply { rightMargin = dip(8f) })
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, dip(46f)))

        topicScroll.isHorizontalScrollBarEnabled = false
        topicScroll.addView(topicRow)
        topicRow.setPadding(dip(8f), 0, dip(8f), 0)
        if (query.isEmpty()) addView(topicScroll, LayoutParams(LayoutParams.MATCH_PARENT, dip(38f)))

        list.divider = null
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.isVerticalScrollBarEnabled = false
        list.adapter = adapter
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        noteView.orientation = VERTICAL
        noteView.gravity = Gravity.CENTER
        noteView.setPadding(dip(24f), 0, dip(24f), 0)
        noteView.addView(progress, LayoutParams(dip(34f), dip(34f)).apply { bottomMargin = dip(12f) })
        noteText.gravity = Gravity.CENTER
        noteText.sp(14f)
        noteView.addView(noteText)
        noteButton.gravity = Gravity.CENTER
        noteButton.sp(14f)
        noteButton.setPadding(dip(18f), 0, dip(18f), 0)
        noteButton.setOnClickListener { feedback.keyDown(null, settings); problem = null; render(); actions.loadPacks() }
        noteView.addView(noteButton, LayoutParams(LayoutParams.WRAP_CONTENT, dip(38f)).apply { topMargin = dip(10f) })
        addView(noteView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun show(catalogue: List<PackOffer>) {
        this.catalogue = catalogue
        find()
    }

    fun fail(reason: String) {
        problem = reason
        render()
    }

    /** The packs that are on this phone, and the ones on their way. */
    fun mark(added: Set<String>, adding: Set<String>) {
        this.added = added
        this.adding = adding
        adapter.notifyDataSetChanged()
    }

    private fun find() {
        val all = catalogue.orEmpty()
        offers = if (query.isEmpty()) PackCatalogue.topic(all, topic) else PackCatalogue.find(all, query)
        render()
        list.setSelection(0)
    }

    private fun render() {
        val loading = catalogue == null && problem == null
        list.visibility = if (offers.isEmpty()) View.GONE else View.VISIBLE
        noteView.visibility = if (offers.isEmpty()) View.VISIBLE else View.GONE
        progress.visibility = if (loading) View.VISIBLE else View.GONE
        noteButton.visibility = if (problem != null) View.VISIBLE else View.GONE
        noteText.text = problem ?: if (loading) settings.say("Loading packs…", "טוען חבילות…") else settings.say("No packs found.", "לא נמצאו חבילות.")
        adapter.notifyDataSetChanged()
    }

    private fun fillTopics() {
        topicRow.removeAllViews()
        for (each in PackTopic.entries) {
            if (each == PackTopic.HEBREW && "he" !in settings.enabledLanguages) continue
            val chip = TextView(context).apply {
                text = settings.say(each.en, each.he)
                gravity = Gravity.CENTER
                dpSize(13f)
                setPadding(dip(14f), 0, dip(14f), 0)
                setTextColor(settings.theme.textColor)
                background = lit(if (each == topic) ThemeRender.withAlpha(settings.theme.accentColor, 0.35f) else keyFill(settings.theme, true),
                    settings.theme.textColor, dip(15f).toFloat())
                setOnClickListener { feedback.keyDown(null, settings); topic = each; fillTopics(); find() }
            }
            topicRow.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, dip(30f)).apply { rightMargin = dip(6f) })
        }
    }

    /** One pack. */
    private inner class Card : LinearLayout(context) {
        private val title = TextView(context)
        private val author = TextView(context)
        private val cells = List(previews) { StickerCell(context) }
        private val plus = iconButton(R.drawable.ic_add, 9f)
        private val ring = ProgressBar(context)
        private var offer: PackOffer? = null

        init {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dip(12f), dip(6f), dip(8f), dip(6f))
            val names = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            for (name in listOf(title, author)) { name.maxLines = 1; name.ellipsize = TextUtils.TruncateAt.END }
            title.dpSize(14f)
            title.typeface = Fonts.medium(context)
            author.dpSize(12f)
            names.addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            // Only as wide as its text, so that a Hebrew name is next to the title too.
            names.addView(author, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = dip(8f) })
            val row = LinearLayout(context)
            cells.forEach { row.addView(it, LayoutParams(0, dip(58f), 1f)) }
            val content = LinearLayout(context).apply { orientation = VERTICAL }
            content.addView(names, LayoutParams(LayoutParams.MATCH_PARENT, dip(22f)))
            content.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, dip(58f)))
            addView(content, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            val button = FrameLayout(context)
            button.addView(plus, FrameLayout.LayoutParams(dip(40f), dip(40f)))
            button.addView(ring, FrameLayout.LayoutParams(dip(26f), dip(26f), Gravity.CENTER))
            addView(button, LayoutParams(dip(40f), dip(40f)).apply { leftMargin = dip(8f) })
            plus.setOnClickListener {
                feedback.keyDown(null, settings)
                offer?.let { if (it.id in added) actions.openStickers(it.id) else actions.addPack(it) }
            }
        }

        fun show(offer: PackOffer) {
            this.offer = offer
            val t = settings.theme
            title.text = offer.title
            title.setTextColor(t.textColor)
            // A long title keeps some room for the plus, and the maker's name goes first when there is none left.
            title.maxWidth = resources.displayMetrics.widthPixels * 3 / 5
            author.text = offer.author
            author.setTextColor(ThemeRender.withAlpha(t.textColor, 0.6f))
            cells.forEachIndexed { i, cell ->
                val name = "${offer.id}/$i"
                if (cell.tag != name) cell.showsWaiting = true
                cell.style(settings)
                pictures.show(cell, name) { actions.preview(offer, i) }
            }
            val busy = offer.id in adding
            val here = offer.id in added
            ring.visibility = if (busy) View.VISIBLE else View.GONE
            ring.indeterminateTintList = ColorStateList.valueOf(t.accentColor)
            plus.visibility = if (busy) View.INVISIBLE else View.VISIBLE
            plus.setImageResource(if (here) R.drawable.ic_done else R.drawable.ic_add)
            plus.imageTintList = ColorStateList.valueOf(if (here) t.textColor else t.accentTextColor)
            plus.background = lit(if (here) keyFill(t, true) else t.accentColor, if (here) t.textColor else t.accentTextColor, dip(20f).toFloat())
            plus.contentDescription = if (here) settings.say("Open ${offer.title}", "פתיחת ${offer.title}")
                else settings.say("Add ${offer.title}", "הוספת ${offer.title}")
        }
    }

    /** Not in onMeasure: beside the navigation buttons Android first measures a keyboard for the whole screen, every time. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val fitting = maxOf(MIN_PREVIEWS, (w - dip(70f)) / dip(66f))
        if (fitting == previews) return
        previews = fitting
        list.adapter = adapter  // new cards with the new number of stickers
    }

    override fun applyTheme(s: YboardSettings) {
        settings = s
        val t = s.theme
        back.style(s, if (query.isEmpty()) s.say("Add packs", "הוספת חבילות") else "“$query”")
        searchButton.styleRound(s, s.say("Search packs", "חיפוש חבילות"))
        progress.indeterminateTintList = ColorStateList.valueOf(t.accentColor)
        noteText.setTextColor(ThemeRender.withAlpha(t.textColor, 0.75f))
        noteButton.text = s.say("Try again", "ניסיון נוסף")
        noteButton.setTextColor(t.textColor)
        noteButton.background = lit(keyFill(t, true), t.textColor, dip(19f).toFloat())
        fillTopics()
        render()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        pictures.forget()
    }

    private companion object { const val MIN_PREVIEWS = 5 }
}
