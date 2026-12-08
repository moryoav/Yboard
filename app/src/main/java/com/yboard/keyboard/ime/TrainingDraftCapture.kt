package com.yboard.keyboard.ime

import android.os.Build
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import com.yboard.keyboard.local.TrainingSync
import com.yboard.keyboard.voice.ApiKeyStore

/** Keeps just the latest owned composer text in memory until a clear or close. */
internal class TrainingDraftCapture(
    private val enabled: () -> Boolean = { TrainingSync.state.value.capture },
    private val enqueue: (String, String) -> Unit = TrainingSync::enqueue,
) {
    private var app: String? = null
    private var field: Int? = null
    private var draft: String? = null
    private var generation = 0L

    fun start(info: EditorInfo, connection: InputConnection?, restarting: Boolean) {
        if (!enabled() || !eligible(info) || connection == null) {
            finish()
            return
        }
        val current = snapshot(connection)
        if (restarting && app == info.packageName && field == info.fieldId) {
            if (current == "") cleared() else if (current != draft) draft = null
            return
        }
        finish()
        app = info.packageName
        field = info.fieldId
        draft = current?.takeIf(String::isEmpty)
    }

    fun finish() {
        storeDraft()
        generation++
        app = null
        field = null
        draft = null
    }

    fun selection(connection: InputConnection?, start: Int, end: Int) {
        if (app == null || !enabled() || connection == null) return
        if (start == 0 && end == 0 && snapshot(connection) == "") {
            cleared()
        } else if (draft?.let { maxOf(start, end) > it.length } == true) {
            draft = null
        }
    }

    fun wrap(connection: InputConnection, source: String): InputConnection {
        if (app == null || !enabled() || connection is Observed) return connection
        return Observed(connection, source in TYPED_SOURCES, generation)
    }

    fun observeKeyEvent(connection: InputConnection?, source: String, action: () -> Unit) {
        if (connection == null || app == null || !enabled() || source !in TYPED_SOURCES) {
            action()
            return
        }
        beforeEdit(connection, true)
        action()
        afterEdit(connection)
    }

    private fun beforeEdit(connection: InputConnection, typed: Boolean) {
        val current = snapshot(connection)
        if (current == "" && draft != "") cleared()
        if (!typed || current != draft) draft = null
    }

    private fun afterEdit(connection: InputConnection) {
        val current = snapshot(connection)
        draft = if (draft != null || current == "") current else null
    }

    private fun cleared() {
        storeDraft()
        draft = ""
    }

    private fun storeDraft() {
        if (!enabled()) return
        val source = app ?: return
        val text = draft?.trim()?.takeIf { it.length >= 4 && it.any(Char::isLetter) } ?: return
        if (!ApiKeyStore.looksLikeSecret(text)) enqueue(source, text)
    }

    private inner class Observed(
        private val connection: InputConnection, private val typed: Boolean, private val editor: Long,
    ) :
        InputConnectionWrapper(connection, false) {
        private var depth = 0
        private var edited = false
        private fun active() = editor == generation && enabled()

        override fun beginBatchEdit(): Boolean = super.beginBatchEdit().also { if (it) depth++ }

        override fun endBatchEdit(): Boolean = super.endBatchEdit().also {
            if (depth > 0) depth--
            if (depth == 0 && edited && active()) {
                afterEdit(connection)
                edited = false
            }
        }

        private inline fun edit(action: () -> Boolean): Boolean {
            if (!active()) return action()
            if (!edited) beforeEdit(connection, typed)
            val result = action()
            if (depth == 0) afterEdit(connection) else edited = true
            return result
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
            edit { super.commitText(text, newCursorPosition) }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
            edit { super.setComposingText(text, newCursorPosition) }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean =
            edit { super.deleteSurroundingText(beforeLength, afterLength) }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
            edit { super.deleteSurroundingTextInCodePoints(beforeLength, afterLength) }

        override fun performContextMenuAction(id: Int): Boolean =
            if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText || id == android.R.id.cut) {
                edit { super.performContextMenuAction(id) }
            } else super.performContextMenuAction(id)

        override fun performEditorAction(actionCode: Int): Boolean {
            if (!active() || actionCode != EditorInfo.IME_ACTION_SEND) return super.performEditorAction(actionCode)
            beforeEdit(connection, typed)
            return super.performEditorAction(actionCode).also { if (it) cleared() }
        }
    }

    companion object {
        private val TYPED_SOURCES = setOf("typing", "space", "backspace", "enter", "capitalize_i",
            "replace_word", "glide", "swipe_delete", "suggestion", "emoji_sprinkle")

        private fun eligible(info: EditorInfo): Boolean {
            if (info.packageName !in TrainingSync.apps ||
                info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0 ||
                info.inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
            val variation = info.inputType and InputType.TYPE_MASK_VARIATION
            if (variation != InputType.TYPE_TEXT_VARIATION_NORMAL && variation != InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE &&
                variation != InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE && variation != InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) return false
            val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO ||
                action == EditorInfo.IME_ACTION_NEXT || action == EditorInfo.IME_ACTION_PREVIOUS) return false
            return info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 ||
                action == EditorInfo.IME_ACTION_SEND
        }

        private fun snapshot(connection: InputConnection): String? = runCatching {
            val limit = TrainingSync.MAX_DRAFT_CHARS
            val extracted = connection.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = limit + 1 }, 0)
            if (extracted != null && extracted.startOffset == 0 && extracted.partialStartOffset < 0) {
                return@runCatching extracted.text?.toString()?.takeIf { it.length <= limit }
            }
            if (Build.VERSION.SDK_INT >= 31) {
                val surroundings = connection.getSurroundingText(limit + 1, limit + 1, 0)
                if (surroundings != null) return@runCatching surroundings.text.toString().takeIf {
                    surroundings.offset <= 0 && it.length <= limit
                }
            }
            val before = connection.getTextBeforeCursor(limit + 1, 0) ?: return@runCatching null
            val after = connection.getTextAfterCursor(limit + 1, 0) ?: return@runCatching null
            val selected = connection.getSelectedText(0)?.toString().orEmpty()
            if (before.length + selected.length + after.length > limit) null
            else before.toString() + selected + after
        }.getOrNull()
    }
}
