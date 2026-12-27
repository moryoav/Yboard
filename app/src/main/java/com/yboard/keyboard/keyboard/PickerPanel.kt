package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.icu.text.BreakIterator
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [v] dp in pixels. */
internal fun View.dip(v: Float): Int = (v * resources.displayMetrics.density).roundToInt()

/** [fill] with a light on it while a finger is on the view. */
internal fun lit(fill: Int, textColor: Int, radius: Float): Drawable = StateListDrawable().apply {
    val light = rounded(ThemeRender.withAlpha(textColor, 0.16f), radius)
    addState(intArrayOf(android.R.attr.state_pressed), LayerDrawable(arrayOf(rounded(fill, radius), light)))
    addState(intArrayOf(), rounded(fill, radius))
}

/** Text size in dp. Rows and tabs have a fixed height, so the phone's font size doesn't change them. */
internal fun TextView.dpSize(v: Float) = setTextSize(TypedValue.COMPLEX_UNIT_DIP, v)

/** A symbol to tap, [padding] dp from the edges of its button. */
internal fun View.iconButton(icon: Int, padding: Float) = ImageView(context).apply {
    setImageDrawable(ContextCompat.getDrawable(context, icon))
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    dip(padding).let { setPadding(it, it, it, it) }
}

/** The arrow back to the screen before. */
internal fun View.backButton(feedback: Feedback, onBack: () -> Unit) = iconButton(R.drawable.ic_back, 8f).apply {
    setOnClickListener { feedback.keyDown(null, Prefs.current); onBack() }
}

/** For a round button without a fill of its own. */
internal fun ImageView.styleRound(s: YboardSettings, description: String) {
    imageTintList = ColorStateList.valueOf(s.theme.textColor)
    background = lit(Color.TRANSPARENT, s.theme.textColor, dip(20f).toFloat())
    contentDescription = description
}

/** The look of a key at the bottom. Symbols and letters on it take the theme's color. */
internal fun View.styleKey(s: YboardSettings, functional: Boolean) {
    val t = s.theme
    background = lit(keyFill(t, functional), t.textColor, dip(t.cornerRadius).toFloat())
    (this as? ImageView)?.imageTintList = ColorStateList.valueOf(t.textColor)
    (this as? TextView)?.setTextColor(t.textColor)
}

/** The key that stands out. */
internal fun View.styleAccentKey(s: YboardSettings) {
    background = lit(s.theme.accentColor, s.theme.accentTextColor, dip(s.theme.cornerRadius).toFloat())
    (this as? TextView)?.setTextColor(s.theme.accentTextColor)
}

/** The background of a box that floats over the keyboard. */
internal fun View.floating(s: YboardSettings): Drawable {
    val radius = dip(max(s.theme.cornerRadius, 6f) * 1.3f).toFloat()
    val shadow = rounded(ThemeRender.withAlpha(Color.BLACK, 0.2f), radius)
    return LayerDrawable(arrayOf(shadow, rounded(ThemeRender.popupColor(s.theme), radius))).apply {
        setLayerInset(0, 0, dip(2f), 0, 0)
        setLayerInset(1, 0, 0, 0, dip(2f))
    }
}

/** Shows a box over the keyboard, above what you hold in [owner]. A tap next to the box closes it. */
internal class HoldBox(private val owner: View) {
    private var popup: PopupWindow? = null

    fun open(held: View, box: View, onClosed: () -> Unit = {}): Boolean {
        val keyboard = generateSequence(owner.parent) { it.parent }.firstOrNull { it is KeyboardRootView } as? View
        if (keyboard == null || owner.windowToken == null) return false
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val spot = IntArray(2)
        keyboard.getLocationOnScreen(spot)
        val keyboardOnScreen = spot[1]
        keyboard.getLocationInWindow(spot)
        val (keyboardX, keyboardY) = spot[0] to spot[1]
        held.getLocationInWindow(spot)
        // Everything from here on is measured from the top left corner of the keyboard.
        val gap = owner.dip(4f)
        val x = (spot[0] - keyboardX + (held.width - box.measuredWidth) / 2)
            .coerceAtMost(keyboard.width - box.measuredWidth - gap).coerceAtLeast(gap)
        val heldTop = spot[1] - keyboardY
        val above = heldTop - gap - box.measuredHeight
        val y = if (keyboardOnScreen + above >= 0) above else heldTop + held.height + gap
        // The window also covers the keyboard, so that a tap next to the box only closes it.
        val top = min(0, y)
        val window = FrameLayout(owner.context).apply {
            setOnClickListener { close() }
            addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = x; topMargin = y - top
            })
        }
        close()
        val next = PopupWindow(window, keyboard.width, keyboard.height - top).apply {
            isClippingEnabled = false
            isOutsideTouchable = true
            animationStyle = 0
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            setOnDismissListener { onClosed() }
        }
        try { next.showAtLocation(keyboard, Gravity.TOP or Gravity.LEFT, keyboardX, keyboardY + top) } catch (_: Exception) { return false }
        popup = next
        return true
    }

    fun close() {
        try { popup?.dismiss() } catch (_: Exception) {}
        popup = null
    }
}

/** What the emoji and the sticker screen share: a row of tabs, a list, and keys below it with ABC first and delete last. */
@SuppressLint("ViewConstructor")
abstract class PickerPanel(
    context: Context, private val onBackspace: () -> Unit, onClose: () -> Unit, onSearch: () -> Unit,
) : LinearLayout(context), ThemedPanel {

    final override val coversBar get() = true

    protected var settings = Prefs.current
    protected val feedback = Feedback(context)
    protected val tabs = LinearLayout(context)
    protected val searchButton = iconButton(R.drawable.ic_search, 8f)
    protected val list = ListView(context)
    private val keys = LinearLayout(context)
    private val abc = TextView(context)
    private val back = iconButton(R.drawable.ic_backspace, 10f)
    private val handler = Handler(Looper.getMainLooper())
    private val repeat = object : Runnable {
        override fun run() {
            onBackspace()
            feedback.keyDown(KeyType.BACKSPACE, settings, light = true)
            handler.postDelayed(this, 60L)
        }
    }

    init {
        orientation = VERTICAL
        tabs.gravity = Gravity.CENTER_VERTICAL
        tabs.setPadding(dip(3f), 0, dip(3f), 0)
        searchButton.setOnClickListener { feedback.keyDown(null, settings); onSearch() }
        addView(tabs, LayoutParams(LayoutParams.MATCH_PARENT, dip(46f)))

        list.divider = null
        list.selector = ColorDrawable(Color.TRANSPARENT)
        list.isVerticalScrollBarEnabled = false
        addView(list, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        abc.text = "ABC"
        abc.gravity = Gravity.CENTER
        abc.sp(14f)
        press(abc, null, onClose)
        back.setOnClickListener { onBackspace() }  // from a screen reader; fingers are handled below
        back.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    feedback.keyDown(KeyType.BACKSPACE, settings)
                    onBackspace()
                    handler.postDelayed(repeat, 400L)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; handler.removeCallbacks(repeat) }
            }
            true
        }
        keys.setPadding(dip(4f), dip(3f), dip(4f), dip(5f))
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** Puts [between] between ABC and delete, each with its share of the width. */
    protected fun fillKeys(vararg between: Pair<View, Float>) {
        for ((key, width) in listOf(abc to 1.6f, *between, back to 1.6f)) {
            keys.addView(key, LayoutParams(0, dip(42f), width).apply { setMargins(dip(3f), 0, dip(3f), 0) })
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    protected fun press(key: View, type: KeyType?, action: () -> Unit) {
        key.setOnTouchListener { _, ev -> if (ev.actionMasked == MotionEvent.ACTION_DOWN) feedback.keyDown(type, settings); false }
        key.setOnClickListener { action() }
    }

    /** The title of a part of the list. */
    protected fun newTitle() = TextView(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dip(10f), 0, dip(10f), 0)
        typeface = Fonts.regular(context)
        dpSize(12f)
        layoutParams = android.widget.AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dip(22f))
    }

    protected fun tabFill(active: Boolean): Drawable {
        val t = settings.theme
        return lit(if (active) ThemeRender.withAlpha(t.accentColor, 0.3f) else Color.TRANSPARENT, t.textColor, dip(19f).toFloat())
    }

    override fun applyTheme(s: YboardSettings) {
        settings = s
        val t = s.theme
        abc.typeface = ThemeRender.typeface(context, t)
        abc.styleKey(s, functional = true)
        back.styleKey(s, functional = true)
        back.contentDescription = s.say("Delete", "מחיקה")
        searchButton.imageTintList = ColorStateList.valueOf(t.textColor)
        searchButton.background = lit(keyFill(t, true), t.textColor, dip(19f).toFloat())
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        handler.removeCallbacks(repeat)
    }
}

/** A box of the keyboard's own above the keys. While it is open, the keys type into it and not into the app. */
@SuppressLint("ViewConstructor")
abstract class TypeBar(context: Context, onBack: () -> Unit) : LinearLayout(context), ThemedPanel {

    protected var settings = Prefs.current
    protected val feedback = Feedback(context)
    protected val top = LinearLayout(context)
    private val back = backButton(feedback, onBack)
    private val box = TextView(context)

    var text = ""
        set(value) { field = value; refresh() }

    /** What the box says as long as it is empty. */
    protected abstract val hint: String

    /** The enter key was tapped. */
    abstract fun enter()

    init {
        orientation = VERTICAL
        top.gravity = Gravity.CENTER_VERTICAL
        top.setPadding(dip(6f), dip(6f), dip(10f), dip(2f))
        top.addView(back, LayoutParams(dip(40f), dip(40f)))
        box.sp(16f)
        box.maxLines = 1
        box.ellipsize = TextUtils.TruncateAt.START
        box.gravity = Gravity.CENTER_VERTICAL
        box.setPadding(dip(16f), 0, dip(16f), 0)
        top.addView(box, LayoutParams(0, dip(40f), 1f).apply { leftMargin = dip(6f) })
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun type(letters: String) {
        if (letters != " " || text.isNotEmpty() && !text.endsWith(" ")) text += letters
    }

    /** Takes away the last letter, or the last emoji as a whole. */
    fun delete() {
        val letters = BreakIterator.getCharacterInstance()
        letters.setText(text)
        text = text.take(letters.preceding(text.length).coerceAtLeast(0))
    }

    /** Shows the text and what belongs to it. */
    open fun refresh() {
        val color = settings.theme.textColor
        box.text = text.ifEmpty { hint }
        box.setTextColor(if (text.isEmpty()) ThemeRender.withAlpha(color, 0.55f) else color)
    }

    override fun applyTheme(s: YboardSettings) {
        settings = s
        back.styleRound(s, s.say("Back", "חזרה"))
        box.background = rounded(keyFill(s.theme, false), dip(20f).toFloat())
        refresh()
    }
}
