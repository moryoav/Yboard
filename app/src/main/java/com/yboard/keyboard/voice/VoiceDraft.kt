package com.yboard.keyboard.voice

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** The draft and selection that the recording belongs to. Offsets are UTF-16, like InputConnection. */
data class VoiceDraft(val text: String, val start: Int, val end: Int) {
    init { require(start in 0..end && end <= text.length) }

    val before: String get() = text.substring(0, start)
    val selected: String get() = text.substring(start, end)
    val after: String get() = text.substring(end)

    data class Change(val start: Int, val end: Int, val insert: String)

    /** A single replacement that leaves the shared prefix and suffix in the editor. */
    fun changeTo(revised: String): Change? {
        if (revised == text) return null
        var prefix = 0
        val limit = minOf(text.length, revised.length)
        while (prefix < limit && text[prefix] == revised[prefix]) prefix++
        if (splitsPair(text, prefix) || splitsPair(revised, prefix)) prefix--
        var suffix = 0
        while (prefix + suffix < limit && text[text.lastIndex - suffix] == revised[revised.lastIndex - suffix]) {
            suffix++
        }
        if (splitsPair(text, text.length - suffix) || splitsPair(revised, revised.length - suffix)) suffix--
        return Change(prefix, text.length - suffix, revised.substring(prefix, revised.length - suffix))
    }

    private fun splitsPair(value: String, offset: Int): Boolean =
        offset > 0 && offset < value.length &&
            Character.isHighSurrogate(value[offset - 1]) && Character.isLowSurrogate(value[offset])

    companion object {
        private const val SURROUNDING_LIMIT = 64_000

        internal fun read(connection: InputConnection, start: Int, end: Int): VoiceDraft? {
            val extracted = connection.getExtractedText(ExtractedTextRequest(), 0)
            if (extracted != null && extracted.startOffset == 0 && extracted.partialStartOffset < 0) {
                val text = extracted.text?.toString()
                val first = minOf(extracted.selectionStart, extracted.selectionEnd)
                val last = maxOf(extracted.selectionStart, extracted.selectionEnd)
                if (text != null && first >= 0 && last <= text.length) return VoiceDraft(text, first, last)
            }

            // Some editors expose surrounding text without supporting extracted-text mode.
            val first = minOf(start, end)
            val last = maxOf(start, end)
            if (first < 0 || last >= SURROUNDING_LIMIT) return null
            val before = connection.getTextBeforeCursor(SURROUNDING_LIMIT, 0)?.toString() ?: return null
            if (before.length != first) return null
            val selected = if (first == last) "" else connection.getSelectedText(0)?.toString() ?: return null
            val after = connection.getTextAfterCursor(SURROUNDING_LIMIT, 0)?.toString() ?: return null
            if (selected.length != last - first || after.length >= SURROUNDING_LIMIT) return null
            return VoiceDraft(before + selected + after, first, last)
        }
    }
}
