package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.EmojiSearch
import kotlin.math.max
import kotlin.math.min

/** One emoji. A mark in the corner says that holding it offers more versions. */
@SuppressLint("ViewConstructor", "AppCompatCustomView")
private class EmojiCell(context: Context) : TextView(context) {
    private var color = 0
    private var marked = false
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corner = Path()

    init {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        isHapticFeedbackEnabled = false  // the keyboard's own vibration is used
    }

    fun show(emoji: String, s: YboardSettings) {
        text = emoji
        marked = EmojiSearch.list?.hasOptions(emoji) == true
        if (color == s.theme.textColor) return
        color = s.theme.textColor
        setTextColor(color)
        background = lit(Color.TRANSPARENT, color, dip(10f).toFloat())
        paint.color = ThemeRender.withAlpha(color, 0.45f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val right = w - dip(3f).toFloat()
        val bottom = h - dip(4f).toFloat()
        val size = dip(5f)
        corner.rewind()
        corner.moveTo(right, bottom - size); corner.lineTo(right, bottom); corner.lineTo(right - size, bottom); corner.close()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (marked) canvas.drawPath(corner, paint)
    }
}

/** The versions of an emoji: skin tones next to each other, the person, the woman and the man under each other. */
@SuppressLint("ViewConstructor")
class EmojiChoices(
    context: Context, options: List<List<String>>, current: String, s: YboardSettings, onPick: (String) -> Unit,
) : LinearLayout(context) {

    private val cells = ArrayList<TextView>()
    private val spot = IntArray(2)
    /** The version under the finger that opened the box, once it has slid there. */
    var pointed: String? = null
        private set

    init {
        orientation = VERTICAL
        background = floating(s)
        setPadding(dip(5f), dip(5f), dip(5f), dip(7f))
        for (versions in options) {
            val row = LinearLayout(context)
            for (emoji in versions) {
                val fill = if (emoji == current) ThemeRender.withAlpha(s.theme.accentColor, 0.45f) else Color.TRANSPARENT
                val cell = TextView(context).apply {
                    text = emoji
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    dpSize(28f)
                    setTextColor(s.theme.textColor)
                    background = lit(fill, s.theme.textColor, dip(10f).toFloat())
                    setOnClickListener { onPick(emoji) }
                }
                cells.add(cell)
                row.addView(cell, LayoutParams(dip(44f), dip(44f)))
            }
            addView(row)
        }
    }

    /** The finger that opened the box is now here on the screen. */
    fun point(x: Float, y: Float) {
        pointed = null
        for (cell in cells) {
            cell.getLocationOnScreen(spot)
            cell.isPressed = x >= spot[0] && x < spot[0] + cell.width && y >= spot[1] && y < spot[1] + cell.height
            if (cell.isPressed) pointed = cell.text.toString()
        }
    }
}

/**
 * Tapping and holding emoji, for the emoji screen and the search results ([owner]). A tap types the emoji.
 * Holding one opens its [EmojiChoices] above it: slide to a version and let go, or let go first and tap one.
 * The skin tone and the person chosen there are used for all emoji from then on.
 */
private class EmojiTouch(private val owner: View, private val feedback: Feedback, private val onPick: (String) -> Unit) {
    var settings = Prefs.current
    private val holdBox = HoldBox(owner)
    private var choices: EmojiChoices? = null

    @SuppressLint("ClickableViewAccessibility")
    fun newCell() = EmojiCell(owner.context).apply {
        setOnClickListener { tap(text.toString()) }
        setOnLongClickListener { open(this) }
        setOnTouchListener { _, ev -> follow(ev); false }
    }

    private fun tap(emoji: String) {
        feedback.keyDown(null, settings)
        onPick(emoji)
    }

    private fun choose(emoji: String) {
        close()
        EmojiSearch.list?.let { list -> Prefs.update { it.copy(emojiLook = list.lookOf(emoji, it.emojiLook)) } }
        tap(emoji)
    }

    private fun open(cell: EmojiCell): Boolean {
        val emoji = cell.text.toString()
        val options = EmojiSearch.list?.options(emoji) ?: return false
        if (options.flatten().size < 2) return false
        val box = EmojiChoices(owner.context, options, emoji, settings, ::choose)
        if (!holdBox.open(cell, box) { choices = null }) return false
        choices = box
        feedback.keyDown(null, settings)
        cell.parent.requestDisallowInterceptTouchEvent(true)  // sliding to a version doesn't scroll the list
        return true
    }

    /** The finger that opened the box is still down. */
    private fun follow(ev: MotionEvent) {
        val box = choices ?: return
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> box.point(ev.rawX, ev.rawY)
            MotionEvent.ACTION_UP -> box.pointed?.let(::choose)
        }
    }

    fun close() {
        holdBox.close()
        choices = null
    }
}

/** The emoji screen: one long list of all emoji with the recent ones on top, and tabs that jump to a part of it. */
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context,
    onEmoji: (String) -> Unit,
    onBackspace: () -> Unit,
    onSpace: () -> Unit,
    onClose: () -> Unit,
    onSearch: () -> Unit,
    onStickers: () -> Unit,
) : PickerPanel(context, onBackspace, onClose, onSearch) {

    private class Section(val icon: String, val title: String, val items: List<String>, val kind: Int = EMOJI)
    /** A title or a row of emoji. */
    private class Row(val section: Int, val title: String?, val items: List<String> = emptyList())

    private val tabViews = ArrayList<TextView>()
    private val stickers = iconButton(R.drawable.ic_sticker, 9f)
    private val space = View(context)
    private var sections: List<Section> = emptyList()
    private var rows: List<Row> = emptyList()
    /** Where each section starts in [rows]. */
    private var starts: List<Int> = emptyList()
    private var columns = MIN_COLUMNS
    private var rowWidth = 0
    private var current = 0
    private val touch = EmojiTouch(this, feedback, onEmoji)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 4
        override fun getItemViewType(position: Int) = rows[position].let { if (it.title != null) TITLE else sections[it.section].kind }
        override fun areAllItemsEnabled() = true  // or the tabs do nothing after a click with a mouse
        override fun isEnabled(position: Int) = false  // the emoji are tapped, not the rows

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            if (row.title != null) return (convertView as? TextView ?: newTitle()).apply {
                text = row.title
                setTextColor(ThemeRender.withAlpha(settings.theme.textColor, 0.65f))
            }
            val kind = sections[row.section].kind
            val view = convertView as? LinearLayout ?: newRow(if (kind == KAOMOJI) KAOMOJI_COLUMNS else columns, kind == KAOMOJI)
            for (i in 0 until view.childCount) {
                val cell = view.getChildAt(i) as EmojiCell
                val emoji = row.items.getOrNull(i)
                cell.visibility = if (emoji == null) View.INVISIBLE else View.VISIBLE
                if (emoji != null) cell.show(if (kind == EMOJI) EmojiSearch.withLook(emoji, settings.emojiLook) else emoji, settings)
            }
            return view
        }
    }

    private fun newRow(cells: Int, kaomoji: Boolean) = LinearLayout(context).apply {
        repeat(cells) {
            val cell = touch.newCell()
            if (kaomoji) { cell.dpSize(14f); cell.ellipsize = TextUtils.TruncateAt.END }
            else cell.setTextSize(TypedValue.COMPLEX_UNIT_PX, min(dip(30f).toFloat(), rowWidth * 0.8f / cells))
            addView(cell, LayoutParams(0, dip(44f), 1f))
        }
    }

    init {
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                rows.getOrNull(first)?.let { if (it.section != current) { current = it.section; styleTabs() } }
            }
        })
        press(stickers, null, onStickers)
        press(space, KeyType.SPACE, onSpace)
        fillKeys(stickers to 1.2f, space to 3.8f)
    }

    /** Fills the screen from the emoji of this phone and the recent ones, and goes to the top. */
    fun fill() {
        val he = settings.activeLanguage == "he"
        sections = buildList {
            val recent = Prefs.recentEmoji()
            if (recent.isNotEmpty()) add(Section("🕘", if (he) "בשימוש לאחרונה" else "Recently used", recent, RECENT))
            EmojiSearch.list?.categories.orEmpty().forEach { add(Section(it.icon, if (he) it.he else it.en, it.emoji)) }
            add(Section("ツ", if (he) "קאומוג'י" else "Kaomoji", EmojiSearch.kaomoji(context), KAOMOJI))
        }
        tabs.removeAllViews()
        tabViews.clear()
        tabs.addView(searchButton, LayoutParams(0, dip(38f), 1.15f))
        sections.forEachIndexed { i, section ->
            val tab = TextView(context).apply {
                text = section.icon
                contentDescription = section.title
                gravity = Gravity.CENTER
                includeFontPadding = false
                dpSize(if (section.kind == KAOMOJI) 16f else 18f)
                setOnClickListener { feedback.keyDown(null, settings); goTo(i) }
            }
            tabViews.add(tab)
            tabs.addView(tab, LayoutParams(0, dip(38f), 1f).apply { leftMargin = dip(1f) })
        }
        current = 0
        styleTabs()
        fillRows()
    }

    private fun fillRows() {
        val all = ArrayList<Row>()
        starts = sections.mapIndexed { i, section ->
            val start = all.size
            all.add(Row(i, section.title))
            val items = if (section.kind == RECENT) section.items.take(columns * RECENT_ROWS) else section.items
            items.chunked(if (section.kind == KAOMOJI) KAOMOJI_COLUMNS else columns).forEach { all.add(Row(i, null, it)) }
            start
        }
        rows = all
        list.adapter = adapter
    }

    /** Not in onMeasure: beside the navigation buttons Android first measures a keyboard for the whole screen, every time. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == rowWidth) return
        rowWidth = w
        columns = max(MIN_COLUMNS, w / dip(48f))
        fillRows()
    }

    private fun goTo(section: Int) {
        // Emoji used since the screen was opened come first only now: the list doesn't move while you pick.
        if (sections[section].kind == RECENT) fill()
        list.smoothScrollBy(0, 0)  // ends a fling
        list.setSelection(starts[section])
    }

    private fun styleTabs() {
        val t = settings.theme
        tabViews.forEachIndexed { i, tab ->
            tab.alpha = if (i == current) 1f else 0.6f
            tab.setTextColor(t.textColor)
            tab.background = tabFill(i == current)
        }
    }

    override fun applyTheme(s: YboardSettings) {
        val filled = sections.isNotEmpty() && s.activeLanguage == settings.activeLanguage
        super.applyTheme(s)
        touch.settings = s
        stickers.styleKey(s, functional = true)
        stickers.contentDescription = s.say("Stickers", "מדבקות")
        space.styleKey(s, functional = false)
        space.contentDescription = s.say("Space", "רווח")
        searchButton.contentDescription = s.say("Search emoji", "חיפוש אימוג'י")
        if (filled) { styleTabs(); adapter.notifyDataSetChanged() } else fill()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) touch.close()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        touch.close()
    }

    private companion object {
        const val MIN_COLUMNS = 9
        const val KAOMOJI_COLUMNS = 3
        const val RECENT_ROWS = 3
        const val TITLE = 0
        /** Kinds of sections. Emoji are shown in the look you chose, recent ones as you used them. */
        const val EMOJI = 1
        const val RECENT = 2
        const val KAOMOJI = 3
    }
}

/**
 * Shown above the keys while searching emoji: a search box (filled by typing on the keys)
 * and a row of matching emoji.
 */
@SuppressLint("ViewConstructor")
class EmojiSearchBar(
    context: Context,
    private val onPick: (String) -> Unit,
    onBack: () -> Unit,
) : TypeBar(context, onBack) {

    private val results = LinearLayout(context)
    private val scroll = HorizontalScrollView(context)
    private val message = TextView(context)
    private var found: List<String> = emptyList()
    private val touch = EmojiTouch(this, feedback, onPick)
    override val hint get() = settings.say("Search emoji", "חיפוש אימוג'י")

    init {
        results.orientation = HORIZONTAL
        results.setPadding(dip(8f), 0, dip(8f), 0)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.addView(results)
        val bottomRow = FrameLayout(context)
        bottomRow.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dip(50f)))
        message.sp(13f)
        message.gravity = Gravity.CENTER
        bottomRow.addView(message, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dip(50f)))
        addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, dip(50f)))
    }

    override fun enter() {
        if (text.isNotBlank()) found.firstOrNull()?.let(onPick)
    }

    override fun refresh() {
        super.refresh()
        // The recent emoji as long as nothing is typed.
        found = if (text.isBlank()) Prefs.recentEmoji()
            else EmojiSearch.search(text).map { EmojiSearch.withLook(it, settings.emojiLook) }.distinct()
        results.removeAllViews()
        found.forEach { e ->
            val cell = touch.newCell()
            cell.show(e, settings)
            cell.dpSize(28f)
            results.addView(cell, LayoutParams(dip(48f), dip(48f)).apply { topMargin = dip(1f) })
        }
        scroll.scrollTo(0, 0)
        message.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        message.text = when {
            text.isBlank() -> settings.say("Type a word, like: heart", "הקלידו מילה, למשל: לב")
            else -> settings.say("No emoji found", "לא נמצאו אימוג'י")
        }
        message.setTextColor(ThemeRender.withAlpha(settings.theme.textColor, 0.6f))
    }

    override fun applyTheme(s: YboardSettings) {
        touch.settings = s
        super.applyTheme(s)
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) touch.close()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        touch.close()
    }
}
