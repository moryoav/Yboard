package com.yboard.keyboard

import android.app.Instrumentation
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import com.yboard.keyboard.ime.YboardIME
import com.yboard.keyboard.keyboard.KeyboardRootView
import com.yboard.keyboard.keyboard.ToolbarView
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.text.SentenceContext

/** What checks of the real keyboard need: a box in another app, a look inside the service, and a finger. */
internal abstract class ImeChecks(protected val instrumentation: Instrumentation) {
    protected lateinit var ime: YboardIME
    protected fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { try { block() } catch (error: Throwable) { failure = error } }
        failure?.let { throw it }
    }
    protected fun field(name: String) = YboardIME::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST") protected fun slots() = field("slotWords").get(ime) as List<String>
    protected fun root() = field("root").get(ime) as KeyboardRootView
    protected fun keyboard() = root().keyboard
    protected fun pendingSwipes() = (field("pendingSwipes").get(ime) as Collection<*>).size
    protected fun text() = ime.currentInputConnection?.getTextBeforeCursor(SentenceContext.READ_LIMIT, 0)?.toString().orEmpty()
    protected fun draft() = text() + ime.currentInputConnection.getTextAfterCursor(SentenceContext.READ_LIMIT, 0)?.toString().orEmpty()
    protected fun tapToolbar(x: Float, toolbar: ToolbarView = root().toolbar) {
        val downTime = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, toolbar.height / 2f, 0)
            try { check(toolbar.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    protected fun await(label: String, timeoutMs: Long = 20_000, condition: () -> Boolean): Long {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            var passed = false
            onMain { passed = condition() }
            if (passed) return SystemClock.elapsedRealtime() - start
            SystemClock.sleep(25)
        }
        var details = ""
        onMain { details = "text=${text()}; slots=${slots()}; pending=${pendingSwipes()}; status=${com.yboard.keyboard.local.LocalQwen.status.value}" }
        error("Timed out: $label; $details")
    }
    protected fun launch(value: String, inputType: Int = 131073, options: Int = 0, stickers: Boolean = false, extras: String = ""): Boolean {
        val encoded = java.util.Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
        val command = "am start -W -n com.yboard.keyboard.probe/com.yboard.keyboard.test.EditorProbeActivity -f 0x10008000 --es text64 '$encoded' --ei inputType $inputType --ei imeOptions $options --ez stickers $stickers $extras"
        instrumentation.uiAutomation.executeShellCommand(command).use { fd -> java.io.FileInputStream(fd.fileDescriptor).use { it.readBytes() } }
        SystemClock.sleep(1000)
        var found = false
        val deadline = SystemClock.elapsedRealtime() + 5000
        while (!found && SystemClock.elapsedRealtime() < deadline) {
            onMain {
                val type = Class.forName("android.app.ActivityThread")
                val thread = type.getDeclaredMethod("currentActivityThread").invoke(null)
                val services = type.getDeclaredField("mServices").apply { isAccessible = true }.get(thread) as Map<*, *>
                services.values.filterIsInstance<YboardIME>().firstOrNull { it.isInputViewShown && it.currentInputConnection != null }
                    ?.let { ime = it; found = true }
            }
            if (!found) SystemClock.sleep(100)
        }
        // OnePlus routes password fields to its protected system keyboard.
        if (!found && inputType == 129) return false
        check(found) { "IME service was not started by the probe editor" }
        // The keyboard is connected to a new box a moment before it gets ready for it.
        await("synthetic editor connection") { text() == value && field("editorInfo").get(ime) === ime.currentInputEditorInfo }
        return true
    }

    protected fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(views(view.getChildAt(i)))
    }
    protected fun center(view: View) = IntArray(2).also(view::getLocationOnScreen).let { Pt(it[0] + view.width / 2f, it[1] + view.height / 2f) }
    protected fun shown(text: String, inside: View) =
        views(inside).filterIsInstance<TextView>().firstOrNull { it.isShown && it.text.toString() == text }
    protected fun described(text: String) = views(root()).single { it.isShown && it.contentDescription == text }
    /** A real finger on the screen: down on the first point, held there, and up on the last one. */
    protected fun touch(vararg points: Pt, holdMs: Long = 0) {
        val started = SystemClock.uptimeMillis()
        fun send(action: Int, point: Pt) {
            val event = MotionEvent.obtain(started, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, points.first())
        SystemClock.sleep(holdMs)
        points.drop(1).forEach { send(MotionEvent.ACTION_MOVE, it) }
        send(MotionEvent.ACTION_UP, points.last())
    }
    protected fun find(what: () -> View?): Pt {
        var point: Pt? = null
        await("a view to touch") { what()?.takeIf { it.width > 0 }?.let { point = center(it) }; point != null }
        return point!!
    }
    protected val hold = ViewConfiguration.getLongPressTimeout() + 250L
}
