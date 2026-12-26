package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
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
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.EmojiSearch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private fun View.dp(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

/** [fill] with a light on it while a finger is on the view. */
private fun lit(fill: Int, textColor: Int, radius: Float): Drawable = StateListDrawable().apply {
    val light = rounded(ThemeRender.withAlpha(textColor, 0.16f), radius)
    addState(intArrayOf(android.R.attr.state_pressed), LayerDrawable(arrayOf(rounded(fill, radius), light)))
    addState(intArrayOf(), rounded(fill, radius))
}

/** Text size in dp. Rows and tabs have a fixed height, so the phone's font size doesn't change them. */
private fun TextView.dpSize(v: Float) = setTextSize(TypedValue.COMPLEX_UNIT_DIP, v)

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
        background = lit(Color.TRANSPARENT, color, dp(10f).toFloat())
        paint.color = ThemeRender.withAlpha(color, 0.45f)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val right = w - dp(3f).toFloat()
        val bottom = h - dp(4f).toFloat()
        val size = dp(5f)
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
        val radius = dp(max(s.theme.cornerRadius, 6f) * 1.3f).toFloat()
        val shadow = rounded(ThemeRender.withAlpha(Color.BLACK, 0.2f), radius)
        background = LayerDrawable(arrayOf(shadow, rounded(ThemeRender.popupColor(s.theme), radius))).apply {
            setLayerInset(0, 0, dp(2f), 0, 0)
            setLayerInset(1, 0, 0, 0, dp(2f))
        }
        setPadding(dp(5f), dp(5f), dp(5f), dp(7f))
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
                    background = lit(fill, s.theme.textColor, dp(10f).toFloat())
                    setOnClickListener { onPick(emoji) }
                }
                cells.add(cell)
                row.addView(cell, LayoutParams(dp(44f), dp(44f)))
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
private class EmojiTouch(private val owner: View, private val onPick: (String) -> Unit) {
    var settings = Prefs.current
    val feedback = Feedback(owner.context)
    private var popup: PopupWindow? = null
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
        val keyboard = generateSequence(owner.parent) { it.parent }.firstOrNull { it is KeyboardRootView } as? View
        if (options.flatten().size < 2 || keyboard == null || owner.windowToken == null) return false
        feedback.keyDown(null, settings)
        cell.parent.requestDisallowInterceptTouchEvent(true)  // sliding to a version doesn't scroll the list

        val box = EmojiChoices(owner.context, options, emoji, settings, ::choose)
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val spot = IntArray(2)
        keyboard.getLocationOnScreen(spot)
        val keyboardOnScreen = spot[1]
        keyboard.getLocationInWindow(spot)
        val (keyboardX, keyboardY) = spot[0] to spot[1]
        cell.getLocationInWindow(spot)
        // Everything from here on is measured from the top left corner of the keyboard.
        val gap = owner.dp(4f)
        val x = (spot[0] - keyboardX + (cell.width - box.measuredWidth) / 2)
            .coerceAtMost(keyboard.width - box.measuredWidth - gap).coerceAtLeast(gap)
        val cellTop = spot[1] - keyboardY
        val above = cellTop - gap - box.measuredHeight
        val y = if (keyboardOnScreen + above >= 0) above else cellTop + cell.height + gap
        // The window also covers the keyboard, so that a tap next to the box only closes it.
        val top = min(0, y)
        val window = FrameLayout(owner.context).apply {
            setOnClickListener { close() }
            addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = x; topMargin = y - top
            })
        }
        close()
        choices = box
        popup = PopupWindow(window, keyboard.width, keyboard.height - top).apply {
            isClippingEnabled = false
            isOutsideTouchable = true
            animationStyle = 0
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener { choices = null }
            try {
                showAtLocation(keyboard, Gravity.TOP or Gravity.LEFT, keyboardX, keyboardY + top)
            } catch (_: Exception) {
                choices = null
            }
        }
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
        try { popup?.dismiss() } catch (_: Exception) {}
        popup = null
        choices = null
    }
}

/** The emoji screen: one long list of all emoji with the recent ones on top, and tabs that jump to a part of it. */
@SuppressLint("ViewConstructor")
class EmojiPanel(
    context: Context,
    onEmoji: (String) -> Unit,
    private val onBackspace: () -> Unit,
    onSpace: () -> Unit,
    onClose: () -> Unit,
    onSearch: () -> Unit,
) : LinearLayout(context), ThemedPanel {

    private class Section(val icon: String, val title: String, val items: List<String>, val kind: Int = EMOJI)
    /** A title or a row of emoji. */
    private class Row(val section: Int, val title: String?, val items: List<String> = emptyList())

    override val coversBar get() = true

    private val tabs = LinearLayout(context)
    private val searchButton = ImageView(context)
    private val tabViews = ArrayList<TextView>()
    private val list = ListView(context)
    private val abc = TextView(context)
    private val space = View(context)
    private val back = ImageView(context)
    private var settings = Prefs.current
    private var sections: List<Section> = emptyList()
    private var rows: List<Row> = emptyList()
    /** Where each section starts in [rows]. */
    private var starts: List<Int> = emptyList()
    private var columns = MIN_COLUMNS
    private var rowWidth = 0
    private var current = 0
    private val touch = EmojiTouch(this, onEmoji)
    private val handler = Handler(Looper.getMainLooper())
    private val repeat = object : Runnable {
        override fun run() {
            onBackspace()
            touch.feedback.keyDown(KeyType.BACKSPACE, settings, light = true)
            handler.postDelayed(this, 60L)
        }
    }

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

    private fun newTitle() = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        setPadding(dp(10f), 0, dp(10f), 0)
        typeface = Fonts.regular(context)
        dpSize(12f)
        layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22f))
    }

    private fun newRow(cells: Int, kaomoji: Boolean) = LinearLayout(context).apply {
        repeat(cells) {
            val cell = touch.newCell()
            if (kaomoji) { cell.dpSize(14f); cell.ellipsize = TextUtils.TruncateAt.END }
            else cell.setTextSize(TypedValue.COMPLEX_UNIT_PX, min(dp(30f).toFloat(), rowWidth * 0.8f / cells))
            addView(cell, LayoutParams(0, dp(44f), 1f))
        }
    }

    init {
        orientation = VERTICAL
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dp(3f), 0, dp(3f), 0)
        searchButton.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_search))
        searchButton.scaleType = ImageView.ScaleType.CENTER_INSIDE
        searchButton.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        searchButton.setOnClickListener { touch.feedback.keyDown(null, settings); onSearch() }
        addView(tabs, LayoutParams(LayoutParams.MATCH_PARENT, dp(46f)))

        list.divider = null
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.isVerticalScrollBarEnabled = false
        list.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
            override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                rows.getOrNull(first)?.let { if (it.section != current) { current = it.section; styleTabs() } }
            }
        })
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        abc.text = "ABC"
        abc.gravity = Gravity.CENTER
        abc.sp(14f)
        press(abc, null, onClose)
        press(space, KeyType.SPACE, onSpace)
        back.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_backspace))
        back.scaleType = ImageView.ScaleType.CENTER_INSIDE
        back.setPadding(dp(10f), dp(10f), dp(10f), dp(10f))
        back.setOnClickListener { onBackspace() }  // from a screen reader; fingers are handled below
        back.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    touch.feedback.keyDown(KeyType.BACKSPACE, settings)
                    onBackspace()
                    handler.postDelayed(repeat, 400L)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; handler.removeCallbacks(repeat) }
            }
            true
        }
        val bottom = LinearLayout(context).apply { setPadding(dp(4f), dp(3f), dp(4f), dp(5f)) }
        for ((key, width) in listOf(abc to 1.6f, space to 5f, back to 1.6f)) {
            bottom.addView(key, LayoutParams(0, dp(42f), width).apply { setMargins(dp(3f), 0, dp(3f), 0) })
        }
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun press(key: View, type: KeyType?, action: () -> Unit) {
        key.setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) touch.feedback.keyDown(type, settings); false }
        key.setOnClickListener { action() }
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
        tabs.addView(searchButton, LayoutParams(0, dp(38f), 1.15f))
        sections.forEachIndexed { i, section ->
            val tab = TextView(context).apply {
                text = section.icon
                contentDescription = section.title
                gravity = Gravity.CENTER
                includeFontPadding = false
                dpSize(if (section.kind == KAOMOJI) 16f else 18f)
                setOnClickListener { touch.feedback.keyDown(null, settings); goTo(i) }
            }
            tabViews.add(tab)
            tabs.addView(tab, LayoutParams(0, dp(38f), 1f).apply { leftMargin = dp(1f) })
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
        columns = max(MIN_COLUMNS, w / dp(48f))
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
            tab.background = lit(if (i == current) ThemeRender.withAlpha(t.accentColor, 0.3f) else Color.TRANSPARENT, t.textColor, dp(19f).toFloat())
        }
    }

    override fun applyTheme(s: YboardSettings) {
        val filled = sections.isNotEmpty() && s.activeLanguage == settings.activeLanguage
        settings = s
        touch.settings = s
        val t = s.theme
        val r = dp(t.cornerRadius).toFloat()
        val he = s.activeLanguage == "he"
        abc.setTextColor(t.textColor)
        abc.typeface = ThemeRender.typeface(context, t)
        abc.background = lit(keyFill(t, true), t.textColor, r)
        space.background = lit(keyFill(t, false), t.textColor, r)
        space.contentDescription = if (he) "רווח" else "Space"
        back.background = lit(keyFill(t, true), t.textColor, r)
        back.imageTintList = ColorStateList.valueOf(t.textColor)
        back.contentDescription = if (he) "מחיקה" else "Delete"
        searchButton.imageTintList = ColorStateList.valueOf(t.textColor)
        searchButton.background = lit(keyFill(t, true), t.textColor, dp(19f).toFloat())
        searchButton.contentDescription = if (he) "חיפוש אימוג'י" else "Search emoji"
        if (filled) { styleTabs(); adapter.notifyDataSetChanged() } else fill()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) touch.close()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(repeat)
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
    onPick: (String) -> Unit,
    private val onBack: () -> Unit,
) : LinearLayout(context), ThemedPanel {

    private val backButton = ImageView(context)
    private val queryView = TextView(context)
    private val results = LinearLayout(context)
    private val scroll = HorizontalScrollView(context)
    private val message = TextView(context)
    private var settings = Prefs.current
    private var query = ""
    private var found: List<String> = emptyList()
    private val touch = EmojiTouch(this, onPick)

    init {
        orientation = VERTICAL
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(6f), dp(10f), dp(2f))
        }
        backButton.setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_back))
        backButton.scaleType = ImageView.ScaleType.CENTER_INSIDE
        backButton.setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
        backButton.setOnClickListener { touch.feedback.keyDown(null, settings); onBack() }
        top.addView(backButton, LayoutParams(dp(40f), dp(40f)))
        queryView.sp(16f)
        queryView.maxLines = 1
        queryView.ellipsize = TextUtils.TruncateAt.START
        queryView.gravity = Gravity.CENTER_VERTICAL
        queryView.setPadding(dp(16f), 0, dp(16f), 0)
        top.addView(queryView, LayoutParams(0, dp(40f), 1f).apply { leftMargin = dp(6f) })
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        results.orientation = HORIZONTAL
        results.setPadding(dp(8f), 0, dp(8f), 0)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.addView(results)
        val bottomRow = FrameLayout(context)
        bottomRow.addView(scroll, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(50f)))
        message.sp(13f)
        message.gravity = Gravity.CENTER
        bottomRow.addView(message, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(50f)))
        addView(bottomRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(50f)))
        update("", emptyList())
    }

    fun update(q: String, list: List<String>) {
        query = q
        found = list
        render()
    }

    private fun render() {
        val t = settings.theme
        val he = settings.activeLanguage == "he"
        queryView.text = if (query.isEmpty()) (if (he) "חיפוש אימוג'י" else "Search emoji") else query
        queryView.setTextColor(if (query.isEmpty()) ThemeRender.withAlpha(t.textColor, 0.55f) else t.textColor)
        results.removeAllViews()
        found.forEach { e ->
            val cell = touch.newCell()
            cell.show(e, settings)
            cell.dpSize(28f)
            results.addView(cell, LayoutParams(dp(48f), dp(48f)).apply { topMargin = dp(1f) })
        }
        scroll.scrollTo(0, 0)
        message.visibility = if (found.isEmpty()) View.VISIBLE else View.GONE
        message.text = when {
            query.isBlank() -> if (he) "הקלידו מילה, למשל: לב" else "Type a word, like: heart"
            else -> if (he) "לא נמצאו אימוג'י" else "No emoji found"
        }
        message.setTextColor(ThemeRender.withAlpha(t.textColor, 0.6f))
    }

    override fun applyTheme(s: YboardSettings) {
        settings = s
        touch.settings = s
        val t = s.theme
        backButton.imageTintList = ColorStateList.valueOf(t.textColor)
        backButton.background = lit(Color.TRANSPARENT, t.textColor, dp(20f).toFloat())
        queryView.background = rounded(keyFill(t, false), dp(20f).toFloat())
        render()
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
