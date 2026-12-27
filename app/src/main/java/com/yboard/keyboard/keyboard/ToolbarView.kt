package com.yboard.keyboard.keyboard

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.content.ContextCompat
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.ToolbarShortcut
import com.yboard.keyboard.settings.ToolbarShortcut.*
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.PredictedPunctuation
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The strip above the keys (like Gboard's top bar): shortcut icons, or word suggestions
 * while you type.
 */
class ToolbarView(context: Context) : View(context) {

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Keyboard tools"
    }

    interface Listener {
        fun onToolbar(action: ToolbarShortcut)
        fun onCancelRecording() {}
        fun onSuggestion(index: Int) {}
        fun onSuggestionLongPress(index: Int) {}
        fun onClipboardSuggestion() {}
        fun onDictation() {}
        fun onDictationDiscarded() {}
    }

    var listener: Listener? = null
    var active: ToolbarShortcut? = null
        set(value) {
            field = value
            invalidate()
        }

    private var settings = YboardSettings()
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val feedback = Feedback(context)
    private val handler = Handler(Looper.getMainLooper())
    private var pressed: ToolbarShortcut? = null
    private var pressedModeSwitch = false
    private var pressedSlot = -1
    val suggestionTouchActive: Boolean get() = pressedSlot >= 0
    private var longPressed = false

    fun cancelSuggestionPress() {
        if (pressedSlot < 0) return
        handler.removeCallbacks(longPressRunnable)
        pressedSlot = -1
        invalidate()
    }

    private var suggestions: List<String> = emptyList()
    private var primary = -1
    private var fitSuggestions = false
    private var clipboardSuggestion: String? = null
    private var shortcutsPinned = false

    private var voiceStatus: String? = null
    private var voiceSeconds: Int? = null
    private val voiceRecording get() = voiceSeconds != null

    /** Something you dictated is still being written. A circle turns in the microphone's place, also while you type. */
    var voiceBusy = false
        set(value) {
            if (field == value) return
            field = value
            updateProcessingAnimation()
            invalidate()
        }

    /** How loud you were, a bar for each. The ring holds more of them than the widest strip shows. */
    private val loudness = FloatArray(512)
    private var bars = 0
    /** Goes after [bars] evenly, so the picture glides instead of jumping. */
    private var shownBars = 0f
    private var shownAt = 0L
    private var processingProgress = 0f
    private val processingAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1333L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            processingProgress = it.animatedFraction
            invalidate()
        }
    }

    /** [status] null = voice typing is off. [seconds] is how long you have been recording, if you are. */
    fun setVoice(status: String?, level: Float = 0f, seconds: Int? = null) {
        val changed = status != voiceStatus || (seconds != null) != voiceRecording
        if (!voiceRecording) {
            bars = 0
            shownAt = 0L
        }
        voiceStatus = status
        voiceSeconds = seconds
        if (seconds != null) loudness[bars++ % loudness.size] = level.coerceIn(0f, 1f)
        if (changed) {
            cancelSuggestionPress()
            pressed = null
            pressedModeSwitch = false
            contentDescription = status ?: "Keyboard tools"
            updateProcessingAnimation()
        }
        invalidate()
    }

    val voiceOn: Boolean get() = voiceStatus != null

    private fun updateProcessingAnimation() {
        val animate = isAttachedToWindow && (voiceOn || voiceBusy) && !voiceRecording && ValueAnimator.areAnimatorsEnabled()
        if (animate && !processingAnimator.isStarted) processingAnimator.start()
        if (!animate) {
            processingAnimator.cancel()
            processingProgress = 0f
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateProcessingAnimation()
    }

    override fun onDetachedFromWindow() {
        processingAnimator.cancel()
        super.onDetachedFromWindow()
    }

    private var shortcuts = settings.toolbarShortcuts.visible
    private fun iconSize(res: Int) = dp(if (res == R.drawable.ic_clipboard || res == R.drawable.ic_palette) 22f else 24f)
    private val icons = HashMap<Int, Drawable>()
    private fun icon(res: Int) = icons.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }

    fun applySettings(s: YboardSettings) {
        if (s.toolbarShortcuts != settings.toolbarShortcuts) {
            cancelSuggestionPress()
            pressed = null
            pressedModeSwitch = false
            shortcuts = s.toolbarShortcuts.visible
            laidOutWidth = -1
        }
        settings = s
        invalidate()
    }

    /**
     * Three words, or with [fitToWidth] as many as there is room for. A fourth one is an emoji.
     * They stay available while the shortcuts are pinned.
     */
    fun setSuggestions(list: List<String>, primaryIndex: Int, fitToWidth: Boolean = false) {
        if (list == suggestions && primaryIndex == primary && fitToWidth == fitSuggestions) return
        cancelSuggestionPress()
        suggestions = list
        primary = primaryIndex
        fitSuggestions = fitToWidth
        invalidate()
    }

    fun setClipboardSuggestion(preview: String?) {
        if (clipboardSuggestion == preview) return
        cancelSuggestionPress()
        pressed = null
        clipboardSuggestion = preview
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private var dictation: String? = null
    private var dictationFailed = false

    /** The text that waits above the keys, or with [failed] the offer to try again. A tap uses it, and × throws it away. */
    fun setDictation(label: String?, failed: Boolean = false) {
        if (label == dictation && failed == dictationFailed) return
        cancelSuggestionPress()
        pressed = null
        dictation = label
        dictationFailed = failed
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private val toolbarIdle: Boolean get() = active == null && !voiceOn
    private val showingDictation: Boolean get() = toolbarIdle && !shortcutsPinned && dictation != null
    private val showingClipboard: Boolean
        get() = toolbarIdle && !shortcutsPinned && dictation == null && clipboardSuggestion != null
    val showingSuggestions: Boolean
        get() = showingDictation || showingClipboard || toolbarIdle && !shortcutsPinned && suggestions.any { it.isNotEmpty() }
    private val showingModeSwitch: Boolean get() = !voiceOn && (showingSuggestions || shortcutsPinned)

    fun resetShortcutMode() {
        pressedModeSwitch = false
        if (!shortcutsPinned) return
        shortcutsPinned = false
        invalidate()
    }

    private fun switchToolbarMode(): Boolean {
        if (!showingModeSwitch) return false
        cancelSuggestionPress()
        pressed = null
        pressedModeSwitch = false
        shortcutsPinned = !shortcutsPinned
        if (!shortcutsPinned) active?.let { listener?.onToolbar(it) }
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        return true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), dp(BAR_HEIGHT).roundToInt())
    }

    private data class Slot(
        val shortcut: ToolbarShortcut?,
        val left: Float,
        val right: Float,
        private val iconCenterFraction: Float = 0.5f,
    ) {
        val width: Float get() = right - left
        val iconCenter: Float get() = left + width * iconCenterFraction
    }

    private val micR get() = dp(19f)
    private var slots = emptyList<Slot>()
    private var textSlot: Slot? = null
    private var switchWidth = 0f
    private var laidOutWidth = -1
    private var laidOutShortcuts = emptyList<ToolbarShortcut>()
    private var laidOutVoice = false
    private var laidOutRecording = false
    private var laidOutSuggestions = false
    private var laidOutModeSwitch = false

    /** The same slots drive drawing and hit testing. A null shortcut holds text. */
    private fun updateSlots() {
        val suggest = showingSuggestions
        val showSwitch = showingModeSwitch
        if (laidOutWidth == width && laidOutShortcuts == shortcuts &&
            laidOutVoice == voiceOn && laidOutRecording == voiceRecording &&
            laidOutSuggestions == suggest && laidOutModeSwitch == showSwitch
        ) return
        laidOutWidth = width
        laidOutShortcuts = shortcuts
        laidOutVoice = voiceOn
        laidOutRecording = voiceRecording
        laidOutSuggestions = suggest
        laidOutModeSwitch = showSwitch
        switchWidth = if (showSwitch) min(dp(48f), width / 3f) else 0f
        val remainingWidth = width - switchWidth

        if (!voiceOn && !suggest) {
            val slotWidth = remainingWidth / shortcuts.size.coerceAtLeast(1)
            slots = shortcuts.mapIndexed { index, shortcut ->
                Slot(shortcut, switchWidth + slotWidth * index, switchWidth + slotWidth * (index + 1))
            }
            textSlot = null
            return
        }

        val items = if (voiceOn) buildList {
            // The left slot becomes Cancel even if the Settings shortcut is hidden.
            if (voiceRecording || MENU in shortcuts) add(MENU)
            add(null)
            add(MIC)
        } else buildList {
            // Suggestions go where the first shortcut that they replace used to be.
            val keeps = settings.toolbarShortcuts::keepsDuringSuggestions
            val split = shortcuts.indexOfFirst { !keeps(it) }.coerceAtLeast(0)
            addAll(shortcuts.take(split))
            add(null)
            addAll(shortcuts.drop(split).filter(keeps))
        }
        val flexibleCount = shortcuts.count { it != MIC && it != STICKER }.coerceAtLeast(3)
        val reserved = (if (MIC in items) dp(54f) else 0f) + (if (STICKER in items) dp(46f) else 0f)
        val fixedScale = if (reserved > 0f) {
            min(1f, (remainingWidth - dp(28f) * flexibleCount).coerceAtLeast(remainingWidth / 2f) / reserved)
        } else 1f
        val freeWidth = remainingWidth - reserved * fixedScale
        val ordinaryWidth = freeWidth / flexibleCount
        // As far from the edge as Stop, so the sound gets all the room between them.
        val menuWidth = if (voiceRecording) min(dp(54f), freeWidth / 2f) else ordinaryWidth
        val textWidth = freeWidth - if (MENU in items) menuWidth else 0f
        var left = switchWidth
        slots = items.map { shortcut ->
            val slotWidth = when (shortcut) {
                MENU -> menuWidth
                MIC -> dp(54f) * fixedScale
                STICKER -> dp(46f) * fixedScale
                null -> textWidth
                else -> ordinaryWidth
            }
            val iconCenterFraction = when (shortcut) {
                MENU -> if (voiceRecording) 29f / 54f else 0.5f
                MIC -> 25f / 54f
                STICKER -> 25f / 46f
                else -> 0.5f
            }
            Slot(shortcut, left, left + slotWidth, iconCenterFraction).also { left = it.right }
        }
        textSlot = slots.firstOrNull { it.shortcut == null }
    }

    override fun onDraw(canvas: Canvas) {
        updateSlots()
        val cy = height / 2f
        if (switchWidth > 0f) {
            val cx = switchWidth / 2f
            val color = settings.theme.textColor
            if (pressedModeSwitch) {
                paint.color = ThemeRender.withAlpha(color, 0.12f)
                canvas.drawCircle(cx, cy, min(micR, cx), paint)
            }
            val icon = if (shortcutsPinned) R.drawable.ic_chevron_left else R.drawable.ic_grid
            drawIcon(canvas, icon, cx, cy, min(iconSize(icon), switchWidth), ThemeRender.withAlpha(color, 0.92f))
        }
        val voice = voiceStatus
        for (slot in slots) {
            when (val shortcut = slot.shortcut) {
                null -> when {
                    voice != null -> voiceSeconds?.let { drawRecording(canvas, voice, it, slot, cy) } ?: drawVoiceStatus(canvas, voice, slot, cy)
                    showingDictation -> drawDictation(canvas, slot, cy)
                    showingClipboard -> drawClipboardSuggestion(canvas, clipboardSlot(slot), cy)
                    else -> drawSuggestions(canvas, slot, cy)
                }
                MIC -> if (voice != null || voiceBusy) drawVoiceMic(canvas, slot, cy) else drawIdleMic(canvas, slot, cy)
                else -> drawToolIcon(canvas, slot, shortcut, cy)
            }
        }
    }

    private fun drawIdleMic(canvas: Canvas, slot: Slot, cy: Float) {
        val t = settings.theme
        val cx = slot.iconCenter
        val radius = min(micR, slot.width / 2f)
        // Same look as the keys (see-through on see-through themes), like Gboard.
        paint.color = ThemeRender.withAlpha(t.keyColor, if (t.keyOpacity < 0.5f) min(t.keyOpacity * 1.4f, 0.5f) else t.keyOpacity)
        canvas.drawCircle(cx, cy, radius, paint)
        if (pressed == MIC) {
            paint.color = ThemeRender.withAlpha(t.textColor, 0.15f)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        drawIcon(canvas, MIC.icon, cx, cy, min(dp(24f), slot.width), t.textColor)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = javaClass.name
        if (showingModeSwitch) {
            val label = if (shortcutsPinned) R.string.show_suggestions else R.string.show_shortcuts
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_switch_toolbar, context.getString(label)))
        }
        if (listener != null && showsVoiceAction()) {
            val label = if (voiceRecording) "Stop recording" else "Start voice recording"
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_voice_input, label))
        }
        if (listener != null && voiceRecording) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.action_cancel_recording, context.getString(R.string.cancel_recording),
            ))
        }
        if (listener != null && showsSticker()) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_stickers, "Stickers"))
        }
        if (listener != null && showingClipboard) {
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_paste_clipboard, context.getString(R.string.paste_clipboard_text)))
        }
        if (listener != null && showingDictation) {
            val use = if (dictationFailed) R.string.retry_dictation else R.string.use_dictation
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_use_dictation, context.getString(use)))
            info.addAction(AccessibilityNodeInfo.AccessibilityAction(R.id.action_discard_dictation, context.getString(R.string.discard_dictation)))
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == R.id.action_switch_toolbar && switchToolbarMode()) return true
        if (action == R.id.action_cancel_recording && voiceRecording) {
            listener?.let {
                it.onCancelRecording()
                return true
            }
        }
        if (action == R.id.action_voice_input && showsVoiceAction()) {
            listener?.let {
                it.onToolbar(MIC)
                return true
            }
        }
        if (action == R.id.action_paste_clipboard && showingClipboard) {
            listener?.let {
                it.onClipboardSuggestion()
                return true
            }
        }
        if ((action == R.id.action_use_dictation || action == R.id.action_discard_dictation) && showingDictation) {
            listener?.let {
                if (action == R.id.action_use_dictation) it.onDictation() else it.onDictationDiscarded()
                return true
            }
        }
        if (action == R.id.action_stickers && showsSticker()) {
            listener?.let {
                it.onToolbar(STICKER)
                return true
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private fun showsSticker(): Boolean {
        updateSlots()
        return slots.any { it.shortcut == STICKER }
    }

    private fun showsVoiceAction(): Boolean {
        updateSlots()
        return (!voiceOn || voiceRecording) && slots.any { it.shortcut == MIC }
    }

    private fun cancelsRecording(shortcut: ToolbarShortcut) = voiceRecording && shortcut == MENU

    /** A picture of the sound from × to Stop, with the word and the time above its ends. */
    private fun drawRecording(canvas: Canvas, status: String, seconds: Int, slot: Slot, cy: Float) {
        val left = slot.left + dp(2f)
        val right = slot.right - dp(6f)
        text.typeface = Fonts.medium(context)
        text.textSize = dp(12.5f)
        text.color = ThemeRender.withAlpha(settings.theme.textColor, 0.85f)
        val fm = text.fontMetrics
        val labelY = cy - dp(12f) - (fm.ascent + fm.descent) / 2f
        val time = "${seconds / 60}:${"${seconds % 60}".padStart(2, '0')}"
        canvas.drawText(status, left + text.measureText(status) / 2f, labelY, text)
        canvas.drawText(time, right - text.measureText(time) / 2f, labelY, text)

        val now = SystemClock.uptimeMillis()
        if (shownAt == 0L || !ValueAnimator.areAnimatorsEnabled()) shownBars = bars.toFloat()
        else shownBars += (bars - shownBars) * min(1f, (now - shownAt) / 100f)
        shownAt = now
        if (bars - shownBars > 0.01f) postInvalidateOnAnimation()

        val y = cy + dp(7.5f)
        val half = dp(1.25f)
        val newest = right - half
        for (bar in bars - 1 downTo bars - loudness.size) {
            val x = newest - (shownBars - 1 - bar) * dp(4.5f)
            if (x < left + half) break
            // It grows while it comes in from the right, and fades on its way to the left.
            val grown = 1f - max(0f, x - newest) / dp(4.5f)
            if (grown <= 0f) continue
            val level = if (bar < 0) 0f else loudness[bar % loudness.size]
            val height = half + dp(9.75f) * level * grown
            paint.color = ThemeRender.withAlpha(settings.theme.accentColor, (1f - 0.8f * (right - x) / (right - left)) * grown)
            canvas.drawRoundRect(x - half, y - height, x + half, y + height, half, half, paint)
        }
    }

    private fun drawVoiceStatus(canvas: Canvas, status: String, slot: Slot, cy: Float) {
        val cx = width / 2f
        // Keep equal room on both sides of the toolbar center, inside the button slots.
        val available = 2f * min(cx - slot.left, slot.right - cx) - dp(10f)
        if (available <= 0f) return
        val t = settings.theme
        text.typeface = Fonts.medium(context)
        text.textSize = dp(15f)
        text.color = ThemeRender.withAlpha(t.textColor, 0.85f)
        val label = TextUtils.ellipsize(status, text, available, TextUtils.TruncateAt.END)
        val fm = text.fontMetrics
        canvas.drawText(label, 0, label.length, cx, cy - (fm.ascent + fm.descent) / 2f, text)
    }

    private fun clipboardSlot(slot: Slot): Slot {
        // Aim for the toolbar midpoint while leaving enough room for a preview beside reordered shortcuts.
        val minHalfWidth = dp(48f)
        if (slot.width <= 2f * minHalfWidth) return slot
        val center = (width / 2f).coerceIn(slot.left + minHalfWidth, slot.right - minHalfWidth)
        val halfWidth = min(center - slot.left, slot.right - center)
        return slot.copy(left = center - halfWidth, right = center + halfWidth)
    }

    private fun drawClipboardSuggestion(canvas: Canvas, slot: Slot, cy: Float) {
        val preview = clipboardSuggestion ?: return
        val theme = settings.theme
        val iconSize = dp(18f)
        val gap = dp(8f)
        val available = slot.width - dp(24f) - iconSize - gap
        if (available <= 0f) return
        text.typeface = Fonts.medium(context)
        text.textSize = dp(16.5f)
        text.color = theme.textColor
        val label = TextUtils.ellipsize(preview, text, available, TextUtils.TruncateAt.END).toString()
        val labelWidth = text.measureText(label)
        val cx = (slot.left + slot.right) / 2f
        val iconX = cx - (labelWidth + gap) / 2f
        paint.color = ThemeRender.withAlpha(theme.textColor, if (pressedSlot == 0) 0.16f else 0.08f)
        canvas.drawRoundRect(slot.left + dp(2f), dp(5f), slot.right - dp(2f), height - dp(5f), dp(12f), dp(12f), paint)
        drawIcon(canvas, CLIPBOARD.icon, iconX, cy, iconSize, theme.textColor)
        val fm = text.fontMetrics
        canvas.drawText(label, cx + (iconSize + gap) / 2f, cy - (fm.ascent + fm.descent) / 2f, text)
    }

    /** Where the × of the waiting text begins. */
    private fun discardLeft(slot: Slot) = slot.right - min(dp(46f), slot.width / 3f)

    private fun drawDictation(canvas: Canvas, slot: Slot, cy: Float) {
        val theme = settings.theme
        val left = slot.left + dp(2f)
        val right = slot.right - dp(2f)
        val split = discardLeft(slot)
        paint.color = ThemeRender.withAlpha(theme.textColor, 0.08f)
        canvas.drawRoundRect(left, dp(5f), right, height - dp(5f), dp(12f), dp(12f), paint)
        if (pressedSlot >= 0) {
            canvas.save()
            if (pressedSlot == DISCARD) canvas.clipRect(split, 0f, right, height.toFloat())
            else canvas.clipRect(left, 0f, split, height.toFloat())
            canvas.drawRoundRect(left, dp(5f), right, height - dp(5f), dp(12f), dp(12f), paint)
            canvas.restore()
        }
        paint.color = ThemeRender.withAlpha(theme.textColor, 0.18f)
        canvas.drawRect(split - dp(0.5f), cy - dp(9f), split + dp(0.5f), cy + dp(9f), paint)
        drawIcon(canvas, R.drawable.ic_close, (split + right) / 2f, cy, min(dp(20f), right - split), ThemeRender.withAlpha(theme.textColor, 0.92f))

        val iconSize = dp(20f)
        val iconLeft = left + dp(8f)
        val icon = if (dictationFailed) R.drawable.ic_retry else MIC.icon
        drawIcon(canvas, icon, iconLeft + iconSize / 2f, cy, iconSize, if (dictationFailed) theme.textColor else theme.accentColor)
        val labelLeft = iconLeft + iconSize + dp(6f)
        text.typeface = Fonts.medium(context)
        text.textSize = dp(16.5f)
        text.color = theme.textColor
        val label = TextUtils.ellipsize(dictation, text, split - dp(6f) - labelLeft, TextUtils.TruncateAt.END)
        val fm = text.fontMetrics
        canvas.drawText(label, 0, label.length, labelLeft + text.measureText(label, 0, label.length) / 2f, cy - (fm.ascent + fm.descent) / 2f, text)
    }

    /** Stop while recording, then show progress in the same button slot. */
    private fun drawVoiceMic(canvas: Canvas, slot: Slot, cy: Float) {
        val t = settings.theme
        val cx = slot.iconCenter
        val radius = min(micR, slot.width / 2f)
        if (voiceRecording) {
            paint.color = if (pressed == MIC) ThemeRender.withAlpha(t.accentColor, 0.76f) else t.accentColor
            canvas.drawCircle(cx, cy, radius, paint)
            paint.color = t.accentTextColor
            val half = min(dp(7f), radius / 2f)
            canvas.drawRoundRect(cx - half, cy - half, cx + half, cy + half, dp(2f), dp(2f), paint)
            return
        }
        paint.color = ThemeRender.withAlpha(t.accentColor, 0.13f)
        canvas.drawCircle(cx, cy, radius, paint)
        val ring = radius * 0.63f
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dp(2.6f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = ThemeRender.withAlpha(t.accentColor, 0.28f)
        canvas.drawCircle(cx, cy, ring, paint)
        paint.color = t.accentColor
        val sweep = 112f + 42f * kotlin.math.sin(processingProgress * (2f * Math.PI.toFloat()))
        canvas.drawArc(cx - ring, cy - ring, cx + ring, cy + ring, processingProgress * 360f - 90f,
            sweep, false, paint)
        paint.style = Paint.Style.FILL
    }

    private fun drawToolIcon(canvas: Canvas, slot: Slot, shortcut: ToolbarShortcut, cy: Float) {
        val t = settings.theme
        val cx = slot.iconCenter
        val radius = min(micR, slot.width / 2f)
        val isActive = shortcut == active
        if (isActive) {
            paint.color = ThemeRender.withAlpha(t.accentColor, 0.32f)
            canvas.drawCircle(cx, cy, radius, paint)
        } else if (shortcut == pressed) {
            paint.color = ThemeRender.withAlpha(t.textColor, 0.12f)
            canvas.drawCircle(cx, cy, radius, paint)
        }
        val icon = if (cancelsRecording(shortcut)) R.drawable.ic_close else shortcut.icon
        val size = min(iconSize(icon), slot.width)
        drawIcon(canvas, icon, cx, cy, size, ThemeRender.withAlpha(t.textColor, if (isActive) 1f else 0.92f))
    }

    /** Strip text size; a bit smaller when long chips (like email endings) wouldn't fit. */
    private var stripTextSize = 0f

    /** The widths of [count] words. Equal, unless a long one (like an email) needs more room. */
    private fun wordWidths(total: Float, count: Int = 3): List<Float> {
        val even = total / count
        text.typeface = Fonts.medium(context)
        fun needs(size: Float): List<Float> {
            text.textSize = size
            return List(count) { i ->
                suggestions.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let { text.measureText(it) + dp(16f) } ?: 0f
            }
        }
        stripTextSize = dp(16.5f)
        var need = needs(stripTextSize)
        if (need.all { it <= even }) return need.map { even }
        if (need.sum() > total) {
            val scale = total / need.sum()
            // Next to an emoji, long words are easier to tell apart without the last one.
            if (scale < 0.75f && count == 3 && suggestions.size > 3) return wordWidths(total, 2)
            stripTextSize *= scale.coerceIn(0.75f, 1f)
            need = needs(stripTextSize)
        }
        val sum = need.sum()
        return if (sum <= total) need.map { it + (total - sum) / count }  // all fit: share the spare room
        else need.map { total * it / sum }                                  // too long: share by length
    }

    private data class SuggestionCell(val index: Int, val left: Float, val right: Float) {
        val width: Float get() = right - left
    }

    private fun suggestionCells(slot: Slot): List<SuggestionCell> {
        val available = (slot.width - dp(2f)).coerceAtLeast(0f)
        if (!fitSuggestions) {
            val emoji = if (suggestions.size > 3) dp(44f) else 0f
            var left = slot.left
            val words = wordWidths((available - emoji).coerceAtLeast(0f)).mapIndexed { index, width ->
                SuggestionCell(index, left, left + width).also { left = it.right }
            }
            return if (emoji > 0f) words + SuggestionCell(3, left, left + emoji) else words
        }
        stripTextSize = dp(16.5f)
        text.textSize = stripTextSize
        val widths = suggestions.mapIndexed { index, word ->
            text.typeface = if (index == primary) Fonts.medium(context) else Fonts.regular(context)
            max(dp(48f), text.measureText(word) + dp(16f))
        }
        // A punctuation mark and an emoji only take the room they need.
        val small = suggestions.indices.filter { it != primary && suggestions[it].none(Char::isLetterOrDigit) }
        val selected = mutableListOf<Int>()
        var remaining = available
        if (primary in suggestions.indices) {
            selected += primary
            remaining -= min(available, widths[primary])
        }
        // The first two candidates trade positions to keep the best word prominent.
        for (index in small + (suggestions.indices - small.toSet())) {
            if (index == primary || widths[index] > remaining) continue
            selected += index
            remaining -= widths[index]
        }
        selected.sort()
        val wordCount = selected.count { it !in small }
        val extra = if (wordCount > 0) remaining / wordCount else 0f
        var left = if (wordCount > 0) slot.left else slot.left + remaining
        return selected.map { index ->
            val width = min(available, widths[index]) + if (index in small) 0f else extra
            SuggestionCell(index, left, left + width).also { left = it.right }
        }
    }

    private fun drawSuggestions(canvas: Canvas, slot: Slot, cy: Float) {
        val t = settings.theme
        if (slot.width <= dp(2f)) return
        val cells = suggestionCells(slot)
        val even = !fitSuggestions && abs(cells[0].width - cells[1].width) < 1f
        for ((position, cell) in cells.withIndex()) {
            val i = cell.index
            val left = cell.left
            val w = cell.width
            if (i == pressedSlot && hasSlot(i)) {
                paint.color = ThemeRender.withAlpha(t.textColor, 0.12f)
                canvas.drawRoundRect(left + dp(2f), dp(5f), left + w - dp(2f), height - dp(5f), dp(12f), dp(12f), paint)
            }
            if (position > 0 && (even || (hasSlot(i) && hasSlot(cells[position - 1].index)))) {
                paint.color = ThemeRender.withAlpha(t.textColor, 0.18f)
                canvas.drawRect(left - dp(0.5f), cy - dp(9f), left + dp(0.5f), cy + dp(9f), paint)
            }
            val s = suggestions.getOrNull(i)?.takeIf { it.isNotEmpty() } ?: continue
            text.typeface = if (i == primary) Fonts.medium(context) else Fonts.regular(context)
            text.textSize = if (isEmoji(s)) dp(20f) else stripTextSize
            text.color = if (i == primary) t.textColor else ThemeRender.withAlpha(t.textColor, 0.85f)
            val label = ellipsize(s, w - dp(10f))
            val fm = text.fontMetrics
            canvas.drawText(label, left + w / 2f, cy - (fm.ascent + fm.descent) / 2f, text)
        }
    }

    private fun isEmoji(s: String) = s !in PredictedPunctuation.marks && s.none(Char::isLetterOrDigit)

    private fun ellipsize(s: String, maxW: Float): String {
        if (text.measureText(s) <= maxW) return s
        var end = s.length
        while (end > 1 && text.measureText(s.substring(0, end) + "…") > maxW) end--
        return s.substring(0, end) + "…"
    }

    private fun drawIcon(canvas: Canvas, res: Int, cx: Float, cy: Float, size: Float, color: Int) {
        val d = icon(res)
        val h = size / 2f
        d.setBounds((cx - h).roundToInt(), (cy - h).roundToInt(), (cx + h).roundToInt(), (cy + h).roundToInt())
        d.setTint(color)
        d.draw(canvas)
    }

    private fun actionAt(x: Float): ToolbarShortcut? {
        updateSlots()
        val slot = slots.firstOrNull { x >= it.left && x < it.right } ?: return null
        return slot.shortcut?.takeUnless { it == MIC && voiceOn && !voiceRecording }
    }

    private fun hitsModeSwitch(event: MotionEvent): Boolean {
        updateSlots()
        return event.x >= 0f && event.x < switchWidth && event.y >= 0f && event.y < height
    }

    private fun hasSlot(i: Int) = when {
        showingDictation -> i == 0 || i == DISCARD
        showingClipboard -> i == 0
        else -> suggestions.getOrNull(i)?.isNotEmpty() == true
    }

    private fun slotAt(x: Float): Int {
        if (!showingSuggestions) return -1
        updateSlots()
        val slot = textSlot ?: return -1
        if (showingDictation) return if (x < slot.left || x >= slot.right) -1 else if (x < discardLeft(slot)) 0 else DISCARD
        if (showingClipboard) {
            val clip = clipboardSlot(slot)
            return if (x >= clip.left + dp(2f) && x < clip.right - dp(2f)) 0 else -1
        }
        if (x < slot.left || x >= slot.right - dp(2f)) return -1
        return suggestionCells(slot).firstOrNull { x >= it.left && x < it.right }?.index ?: -1
    }

    private val longPressRunnable = Runnable {
        if (hasSlot(pressedSlot)) {
            longPressed = true
            feedback.keyDown(null, settings, light = true)
            listener?.onSuggestionLongPress(pressedSlot)
            pressedSlot = -1
            invalidate()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                longPressed = false
                pressedModeSwitch = hitsModeSwitch(event)
                pressedSlot = slotAt(event.x)
                pressed = if (pressedSlot >= 0) null else actionAt(event.x)
                if (pressedModeSwitch || pressed != null || hasSlot(pressedSlot)) {
                    feedback.keyDown(null, settings)
                }
                if (pressedSlot >= 0 && !showingDictation && !showingClipboard) handler.postDelayed(longPressRunnable, 500L)
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(longPressRunnable)
                val slot = pressedSlot
                val p = pressed
                val tappedModeSwitch = pressedModeSwitch
                pressed = null
                pressedModeSwitch = false
                pressedSlot = -1
                invalidate()
                if (longPressed) return true
                if (tappedModeSwitch) {
                    if (hitsModeSwitch(event)) switchToolbarMode()
                } else if (slot >= 0) {
                    if (slotAt(event.x) == slot && hasSlot(slot)) {
                        when {
                            showingDictation -> if (slot == DISCARD) listener?.onDictationDiscarded() else listener?.onDictation()
                            showingClipboard -> listener?.onClipboardSuggestion()
                            else -> listener?.onSuggestion(slot)
                        }
                    }
                } else {
                    val a = actionAt(event.x)
                    if (a != null && a == p) {
                        if (cancelsRecording(a)) listener?.onCancelRecording() else listener?.onToolbar(a)
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressRunnable)
                pressed = null
                pressedModeSwitch = false
                pressedSlot = -1
                invalidate()
            }
        }
        return true
    }

    private companion object {
        /** The slot of the × next to a text that waits. */
        const val DISCARD = 1
    }
}
