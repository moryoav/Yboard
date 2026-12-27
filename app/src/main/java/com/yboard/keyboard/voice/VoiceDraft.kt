package com.yboard.keyboard.voice

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** The draft and selection that the recording belongs to. Offsets are UTF-16, like InputConnection. */
data class VoiceDraft(val text: String, val start: Int, val end: Int) {
    init { require(start in 0..end && end <= text.length) }

    val before: String get() = text.substring(0, start)
    val selected: String get() = text.substring(start, end)
    val after: String get() = text.substring(end)

    data class Change(val start: Int, val end: Int, val insert: String) {
        /** Where a cursor at [offset] is afterwards. */
        fun move(offset: Int): Int = if (offset < start) offset else maxOf(offset, end) + insert.length - (end - start)
    }

    /** A change and the selection it leaves. */
    data class Edit(val change: Change, val from: Int, val to: Int)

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

    /** What [revised] has at the cursor or in place of the selection. Null when it changes the text around that too. */
    fun added(revised: String, before: String = this.before): String? =
        if (revised.length >= before.length + after.length && revised.startsWith(before) && revised.endsWith(after))
            revised.substring(before.length, revised.length - after.length) else null

    /**
     * Brings [revised] into a box that has the text [now]. What you typed since then stays, after the dictated words.
     * Null when both changed the same words, or when you selected the place since then: your next key would delete them.
     */
    fun editFor(revised: String, now: VoiceDraft): Edit? {
        val change = changeFor(revised, now) ?: return null
        val from = change.move(now.start)
        val to = change.move(now.end)
        return when {
            // The selection that the dictation replaced is gone. One you made since then stays.
            now == this || from == to -> Edit(change, to, to)
            now.end <= change.start -> Edit(change, now.start, now.end)
            now.start >= change.start -> Edit(change, from, to)
            else -> null
        }
    }

    private fun changeFor(revised: String, now: VoiceDraft): Change? {
        val dictated = changeTo(revised) ?: return null
        val typed = changeTo(now.text) ?: return dictated
        val words = added(revised)
        val typedHere = added(now.text)
        if (words != null && typedHere != null) {
            val rest = if (typedHere.startsWith(selected)) end else start
            val next = now.text.getOrNull(rest).takeIf { rest < now.text.length - after.length }
            return Change(start, rest, spaced(words, next))
        }
        // You typed or deleted something in front of it or behind it.
        if (dictated.end <= typed.start) {
            val insideWord = revised.getOrNull(dictated.start + dictated.insert.length)?.isLetter() == true
            val next = now.text.getOrNull(dictated.end).takeIf { dictated.end == typed.start && !insideWord }
            return dictated.copy(insert = spaced(dictated.insert, next))
        }
        val shift = typed.insert.length - (typed.end - typed.start)
        // You deleted what the dictation replaces anyway.
        if (typed.insert.isEmpty() && typed.start >= dictated.start && typed.end <= dictated.end)
            return dictated.copy(end = dictated.end + shift)
        if (typed.end > dictated.start) return null
        val at = dictated.start + shift
        val previous = now.text.getOrNull(at - 1)
        val insert = when {
            previous == null || previous.isWhitespace() -> dictated.insert.trimStart()
            // The space in front of it is gone.
            text.getOrNull(dictated.start - 1)?.isWhitespace() == true -> spaced(previous, dictated.insert)
            else -> dictated.insert
        }
        return Change(at, dictated.end + shift, insert)
    }

    /** [words] in place of the selection or at the cursor, with the spaces they need there. */
    fun insertion(words: String): Change =
        Change(start, end, spaced(spaced(text.getOrNull(start - 1), words), text.getOrNull(end)))

    /** [words] with a space, if [previous] is a word in front of them. */
    private fun spaced(previous: Char?, words: String): String =
        if (words.isEmpty() || words.first().isWhitespace() || words.first() in CLOSING ||
            previous == null || previous.isWhitespace() || previous in OPENING) words
        else " $words"

    /** [words] with a space, if [next] is a word that follows them. */
    private fun spaced(words: String, next: Char?): String =
        if (words.isEmpty() || words.last().isWhitespace() || next == null || next.isWhitespace() || next in CLOSING) words
        else "$words "

    val atSentenceStart: Boolean
        get() {
            val spaces = before.takeLastWhile { it.isWhitespace() }
            return '\n' in spaces || before.getOrNull(start - spaces.length - 1).let { it == null || it in ".!?…" }
        }

    /** The words of this text that [change] writes. One it changes by a letter counts as a whole. */
    fun wordsAfter(change: Change): String {
        val result = text.replaceRange(change.start, change.end, change.insert)
        fun insideWord(offset: Int) = offset in 1 until result.length && result[offset - 1].isLetter() && result[offset].isLetter()
        var from = change.start
        var to = from + change.insert.length
        while (insideWord(from)) from--
        while (insideWord(to)) to++
        return result.substring(from, to)
    }

    private fun splitsPair(value: String, offset: Int): Boolean =
        offset > 0 && offset < value.length &&
            Character.isHighSurrogate(value[offset - 1]) && Character.isLowSurrogate(value[offset])

    companion object {
        private const val SURROUNDING_LIMIT = 64_000
        /** No space comes in front of these, and none after the ones below. */
        private const val CLOSING = ".,!?;:)]}>”’»…%"
        private const val OPENING = "([{<“‘„«¿¡-־–—/@#_"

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

/** Makes [edit] in a box that has the text [now]. False when the box refuses it or is gone. */
internal fun InputConnection.put(edit: VoiceDraft.Edit, now: VoiceDraft): Boolean {
    val change = edit.change
    beginBatchEdit()
    val done = try {
        if (setSelection(change.start, change.end) && commitText(change.insert, 1)) {
            val cursor = change.start + change.insert.length
            if (edit.from != cursor || edit.to != cursor) setSelection(edit.from, edit.to)
            true
        } else {
            setSelection(now.start, now.end)
            false
        }
    } finally {
        endBatchEdit()
    }
    // A box that has just been closed accepts everything, but it has no text any more.
    return done && getTextBeforeCursor(1, 0) != null
}
