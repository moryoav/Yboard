package com.yboard.keyboard.keyboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.Sticker

/** The top of a screen you came to from another one: the way back and a title. */
@SuppressLint("ViewConstructor")
internal class BackRow(context: Context, feedback: Feedback, onBack: () -> Unit) : LinearLayout(context) {
    private val back = backButton(feedback, onBack)
    private val title = TextView(context)

    init {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dip(6f), 0, dip(6f), 0)
        addView(back, LayoutParams(dip(40f), dip(40f)))
        title.dpSize(17f)
        title.maxLines = 1
        title.ellipsize = TextUtils.TruncateAt.END
        title.typeface = Fonts.medium(context)
        addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dip(6f) })
    }

    fun style(s: YboardSettings, text: String) {
        back.styleRound(s, s.say("Back", "חזרה"))
        title.text = text
        title.setTextColor(s.theme.textColor)
    }
}

/** Making a sticker from [text]: the picture, the text, and every version you made from it so far. */
@SuppressLint("ViewConstructor")
internal class NewStickerPanel(
    context: Context, val text: String,
    onBack: () -> Unit, onEdit: () -> Unit, onAnother: () -> Unit, onSend: (Sticker) -> Unit,
) : LinearLayout(context), ThemedPanel, StickerScreen {

    override val coversBar get() = true

    private var settings = Prefs.current
    private val feedback = Feedback(context)
    private val top = BackRow(context, feedback, onBack)
    private val picture = ImageView(context)
    private val progress = ProgressBar(context)
    private val note = TextView(context)
    private val source = LinearLayout(context)
    private val sourceText = TextView(context)
    private val pen = iconButton(R.drawable.ic_edit, 0f)
    private val versionsTitle = TextView(context)
    private val row = LinearLayout(context)
    private val another = TextView(context)
    private val send = TextView(context)
    private val pictures = StickerPictures(context, dip(180f))

    private var versions: List<Sticker> = emptyList()
    private var busy = false
    private var problem: String? = null
    /** The version you look at. Null for the one in the making, and when that didn't work. */
    private var chosen: Sticker? = null

    init {
        orientation = VERTICAL
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, dip(46f)))

        val stage = FrameLayout(context)
        picture.scaleType = ImageView.ScaleType.FIT_CENTER
        stage.addView(picture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val waiting = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER; setPadding(dip(10f), 0, dip(10f), 0) }
        waiting.addView(progress, LayoutParams(dip(34f), dip(34f)).apply { bottomMargin = dip(12f) })
        note.sp(13f)
        note.gravity = Gravity.CENTER
        waiting.addView(note)
        stage.addView(waiting, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        sourceText.sp(14f)
        sourceText.maxLines = 3
        sourceText.ellipsize = TextUtils.TruncateAt.END
        sourceText.text = text
        source.setPadding(dip(14f), dip(9f), dip(12f), dip(9f))
        source.gravity = Gravity.CENTER_VERTICAL
        source.addView(sourceText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        source.addView(pen, LayoutParams(dip(16f), dip(16f)).apply { leftMargin = dip(8f) })
        source.setOnClickListener { feedback.keyDown(null, settings); onEdit() }
        versionsTitle.dpSize(12f)
        val scroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }
        val side = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        side.addView(source, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        side.addView(versionsTitle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(dip(4f), dip(12f), 0, dip(5f)) })
        side.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val middle = LinearLayout(context).apply { setPadding(dip(10f), 0, dip(10f), dip(4f)) }
        middle.addView(stage, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dip(10f) })
        middle.addView(side, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(middle, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        val keys = LinearLayout(context).apply { setPadding(dip(4f), dip(3f), dip(4f), dip(5f)) }
        for (key in listOf(another, send)) {
            key.gravity = Gravity.CENTER
            key.dpSize(15f)
            key.typeface = Fonts.medium(context)
            keys.addView(key, LayoutParams(0, dip(42f), 1f).apply { setMargins(dip(3f), 0, dip(3f), 0) })
        }
        another.setOnClickListener { feedback.keyDown(null, settings); look(null); onAnother() }
        send.setOnClickListener { feedback.keyDown(null, settings); chosen?.let(onSend) }
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** [versions]: all there are, newest first. [busy]: one more is being made. */
    fun show(versions: List<Sticker>, busy: Boolean) {
        this.versions = versions
        this.busy = busy
        if (busy) problem = null
        val waiting = busy || problem != null
        chosen = versions.firstOrNull { it.path == chosen?.path } ?: versions.firstOrNull().takeIf { !waiting }
        render()
    }

    /** Making one didn't work. */
    fun fail(reason: String) {
        busy = false
        problem = reason
        look(null)
    }

    private fun look(version: Sticker?) {
        chosen = version
        render()
    }

    private fun render() {
        val chosen = chosen
        if (chosen != null) pictures.show(picture, chosen) else pictures.clear(picture)
        progress.visibility = if (chosen == null && busy) View.VISIBLE else View.GONE
        note.visibility = if (chosen == null) View.VISIBLE else View.GONE
        note.text = problem ?: settings.say("Making your sticker…\nYou can go back, it will be kept.", "מכין את המדבקה…\nאפשר לחזור, היא תישמר.")
        enable(another, !busy)
        enable(send, chosen != null)
        versionsTitle.visibility = if (versions.isEmpty()) View.GONE else View.VISIBLE
        row.removeAllViews()
        if (busy && versions.isNotEmpty()) {
            val ring = ProgressBar(context)
            ring.indeterminateTintList = ColorStateList.valueOf(settings.theme.accentColor)
            dip(12f).let { ring.setPadding(it, it, it, it) }
            addVersion(ring, null)
        }
        for ((i, version) in versions.withIndex()) {
            val cell = StickerCell(context)
            pictures.show(cell, version)
            cell.contentDescription = settings.say("Version ${versions.size - i}", "גרסה ${versions.size - i}")
            addVersion(cell, version)
        }
    }

    private fun addVersion(view: View, version: Sticker?) {
        view.background = GradientDrawable().apply {
            cornerRadius = dip(12f).toFloat()
            setColor(ThemeRender.withAlpha(settings.theme.textColor, 0.07f))
            if (version?.path == chosen?.path) setStroke(dip(2f), settings.theme.accentColor)
        }
        view.setOnClickListener { feedback.keyDown(null, settings); look(version) }
        row.addView(view, LayoutParams(dip(50f), dip(50f)).apply { rightMargin = dip(7f) })
    }

    private fun enable(key: View, on: Boolean) {
        key.isEnabled = on
        key.alpha = if (on) 1f else 0.45f
    }

    override fun applyTheme(s: YboardSettings) {
        settings = s
        val t = s.theme
        top.style(s, s.say("New sticker", "מדבקה חדשה"))
        progress.indeterminateTintList = ColorStateList.valueOf(t.accentColor)
        note.setTextColor(ThemeRender.withAlpha(t.textColor, 0.8f))
        source.background = lit(keyFill(t, false), t.textColor, dip(16f).toFloat())
        source.contentDescription = s.say("Change the text: ", "שינוי הטקסט: ") + text
        sourceText.setTextColor(t.textColor)
        pen.imageTintList = ColorStateList.valueOf(ThemeRender.withAlpha(t.textColor, 0.7f))
        versionsTitle.text = s.say("Versions, all kept", "גרסאות, כולן נשמרות")
        versionsTitle.setTextColor(ThemeRender.withAlpha(t.textColor, 0.65f))
        another.text = s.say("Another version", "עוד גרסה")
        another.styleKey(s, functional = false)
        send.text = s.say("Send", "שליחה")
        send.styleAccentKey(s)
        render()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        pictures.forget()
    }
}

/** Searching the stickers on this phone: a box and a row of what was found. Enter shows all of them in the sticker screen. */
@SuppressLint("ViewConstructor")
internal class StickerSearchBar(
    context: Context,
    private val find: (String) -> List<Sticker>,
    private val onPick: (Sticker) -> Unit,
    private val onAll: (query: String, found: List<Sticker>) -> Unit,
    private val onPacks: (query: String) -> Unit,
    onBack: () -> Unit,
) : TypeBar(context, onBack), StickerScreen {

    private val results = LinearLayout(context)
    private val scroll = HorizontalScrollView(context)
    private val message = TextView(context)
    private val more = TextView(context)
    private val pictures = StickerPictures(context, dip(66f))
    private var found: List<Sticker> = emptyList()
    override val hint get() = settings.say("Search stickers", "חיפוש מדבקות")

    init {
        results.gravity = Gravity.CENTER_VERTICAL
        results.setPadding(dip(8f), 0, dip(8f), 0)
        scroll.isHorizontalScrollBarEnabled = false
        scroll.isFillViewport = true
        scroll.addView(results, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, dip(76f)))
        message.sp(13f)
        more.sp(13f)
        more.gravity = Gravity.CENTER
        more.setPadding(dip(16f), 0, dip(16f), 0)
        more.setOnClickListener { feedback.keyDown(null, settings); onPacks(text.trim()) }
    }

    override fun enter() {
        if (text.isNotBlank()) onAll(text.trim(), found)
    }

    /** The stickers on this phone changed. The row stays when it would show the same, or a tap on it could get lost. */
    fun update() { if (find(text).map { it.path } != found.map { it.path }) refresh() }

    override fun refresh() {
        super.refresh()
        found = find(text)
        results.removeAllViews()
        val empty = found.isEmpty()
        results.gravity = if (empty) Gravity.CENTER else Gravity.CENTER_VERTICAL
        if (empty) {
            message.text = if (text.isBlank()) settings.say("Type a word, like: love", "הקלידו מילה, למשל: אהבה")
                else settings.say("No stickers found", "לא נמצאו מדבקות")
            results.addView(message)
        }
        for (sticker in found.take(MAX_RESULTS)) {
            val cell = StickerCell(context)
            cell.style(settings)
            pictures.show(cell, sticker)
            cell.contentDescription = sticker.text.ifBlank { sticker.emoji }
            cell.setOnClickListener { feedback.keyDown(null, settings); onPick(sticker) }
            results.addView(cell, LayoutParams(dip(72f), dip(72f)))
        }
        if (text.isNotBlank()) results.addView(more, LayoutParams(LayoutParams.WRAP_CONTENT, dip(38f)).apply { leftMargin = dip(12f) })
        scroll.scrollTo(0, 0)
    }

    override fun applyTheme(s: YboardSettings) {
        val t = s.theme
        message.setTextColor(ThemeRender.withAlpha(t.textColor, 0.6f))
        more.text = s.say("Look for packs", "חיפוש חבילות")
        more.setTextColor(t.textColor)
        more.background = lit(keyFill(t, true), t.textColor, dip(19f).toFloat())
        super.applyTheme(s)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        pictures.forget()
    }

    private companion object { const val MAX_RESULTS = 30 }
}

/** A box with a button: for what a new sticker should show, and for finding packs. */
@SuppressLint("ViewConstructor")
internal class AskBar(
    context: Context, private val forPacks: Boolean, private val onDone: (String) -> Unit, onBack: () -> Unit,
) : TypeBar(context, onBack), StickerScreen {

    private val button = TextView(context)
    override val hint get() = if (forPacks) settings.say("Search packs", "חיפוש חבילות")
        else settings.say("What should the sticker show?", "מה יהיה במדבקה?")

    init {
        button.gravity = Gravity.CENTER
        button.sp(14f)
        button.setPadding(dip(18f), 0, dip(18f), 0)
        button.setOnClickListener { feedback.keyDown(null, settings); enter() }
        top.addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, dip(40f)).apply { leftMargin = dip(8f) })
        top.setPadding(dip(6f), dip(6f), dip(10f), dip(6f))
    }

    override fun enter() {
        if (text.isNotBlank()) onDone(text.trim())
    }

    override fun refresh() {
        super.refresh()
        button.alpha = if (text.isBlank()) 0.45f else 1f
    }

    override fun applyTheme(s: YboardSettings) {
        button.text = if (forPacks) s.say("Search", "חיפוש") else s.say("Create", "יצירה")
        button.setTextColor(s.theme.accentTextColor)
        button.background = lit(s.theme.accentColor, s.theme.accentTextColor, dip(20f).toFloat())
        super.applyTheme(s)
    }
}
