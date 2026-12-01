package com.yboard.keyboard.voice

/**
 * Voice commands Yboard understands by itself, instantly and without the internet:
 * "delete that", "replace Monday with Tuesday", "new line", "question mark" and other
 * bounded edits. Open-ended instructions go to the AI.
 */
object LocalCommands {

    /** What a whole-phrase command did (for the log; never contains the user's words). */
    enum class Kind { DELETE_PHRASE, DELETE_WORD, DELETE_SENTENCE, DELETE_ALL, EDIT_TEXT, UNDO, NEW_LINE, NEW_PARAGRAPH, PUNCTUATION, CANCEL_PHRASE, SEND }

    class Match(val kind: Kind, val edit: VoiceEdit)

    private val deletePhrase = setOf(
        "delete that", "delete this", "delete it", "delete", "scratch that", "scratch this", "remove that", "remove this", "remove it", "erase that", "erase this", "erase it",
        "never mind", "nevermind", "take that back", "clear that", "cancel that", "delete what i said",
        "delete what i just said", "go back", "delete the last thing", "delete the last thing i said",
        "delete the last part", "delete that part", "remove what i said", "remove what i just said",
        "erase what i said", "erase what i just said", "get rid of that", "get rid of it", "take that out",
        "delete the last phrase", "remove the last thing", "undo the last thing", "delete all that",
        "delete that please", "delete those words", "delete that sentence i said",
        "מחק", "תמחק", "תמחוק", "תמחקי", "מחקי", "למחוק", "מחק את זה", "תמחק את זה", "תמחוק את זה",
        "תמחקי את זה", "מחקי את זה", "למחוק את זה",
        "תמחק מה שאמרתי", "מחק מה שאמרתי", "תמחק את מה שאמרתי", "מחק את מה שאמרתי", "תמחק את הדבר האחרון",
        "תמחק את מה שכתבת", "מחק את מה שכתבת", "תמחק את זה מה שאמרתי", "תוריד את זה", "תוריד את מה שאמרתי",
        "תבטל את זה בבקשה", "תמחק את החלק האחרון", "מחק את החלק האחרון",
    )
    private val deleteWord = setOf(
        "delete that word", "delete the last word", "delete last word", "delete the word", "delete word",
        "delete a word", "delete one word", "remove the last word", "remove that word", "remove last word",
        "erase the last word", "erase that word", "delete the previous word", "backspace",
        "מחק מילה", "תמחק מילה", "מחק את המילה", "תמחק את המילה", "מחק את המילה האחרונה",
        "תמחק את המילה האחרונה", "תמחקי את המילה האחרונה", "מחקי את המילה האחרונה", "תמחוק את המילה האחרונה",
        "תמחק את המילה הזאת", "מחק את המילה הזאת", "תמחק את המילה הזו", "מחק את המילה הזו", "מחק מילה אחרונה",
        "תמחק מילה אחרונה", "תוריד את המילה האחרונה", "תוריד מילה",
    )
    private val deleteSentence = setOf(
        "delete the last sentence", "delete that sentence", "delete the sentence", "delete last sentence", "delete the previous sentence",
        "remove the last sentence", "remove that sentence", "remove the sentence", "remove last sentence", "remove the previous sentence",
        "erase the last sentence", "erase that sentence", "erase the sentence", "erase last sentence", "erase the previous sentence",
        "תמחק את המשפט", "תמחק את המשפט האחרון", "מחק את המשפט האחרון", "מחק את המשפט", "תמחק את המשפט הזה",
        "מחקי את המשפט האחרון", "תמחקי את המשפט האחרון", "תמחוק את המשפט האחרון", "תוריד את המשפט האחרון",
    )
    private val deleteAll = setOf(
        "delete everything", "clear everything", "delete all", "clear all", "erase everything", "delete all of it",
        "delete it all", "clear it all", "erase it all", "remove everything", "delete all the text", "clear the text",
        "delete the whole thing", "clear the whole thing", "delete all of that", "start over", "clear the box",
        "delete everything i wrote", "delete everything i said",
        "תמחק הכל", "מחק הכל", "תמחק את הכל", "מחק את הכל", "תמחק הכול", "מחק הכול", "תמחק את הכול",
        "מחק את הכול", "תמחקי הכל", "תמחקי הכול", "תמחקי את הכל", "למחוק הכל", "למחוק הכול", "תנקה הכל",
        "תנקה הכול", "נקה הכל", "תמחק את כל הטקסט", "מחק את כל הטקסט", "תמחק את כל מה שכתבתי",
        "תמחק את כל מה שאמרתי", "תמחוק הכל", "תמחוק הכול", "תתחיל מהתחלה",
    )

    /** "Undo" right after "delete everything" brings the text back; otherwise it removes the last phrase. */
    private val undo = setOf(
        "undo", "undo that", "undo this", "בטל", "תבטל", "בטל את זה", "תבטל את זה", "ביטול", "תבטלי",
    )
    /** Only bring text back (do nothing if there's nothing to bring back). */
    private val restore = setOf(
        "bring it back", "bring that back", "bring it all back", "restore", "restore that", "put it back",
        "תחזיר", "תחזיר את זה", "תחזיר את הכל", "תחזיר הכל", "תחזיר הכול", "תחזירי את זה",
    )
    private val newLine = setOf(
        "new line", "newline", "next line", "line break", "enter", "שורה חדשה", "ירידת שורה", "שורה הבאה",
        "רד שורה", "תרד שורה", "אנטר",
        // Common mishearings of "new line".
        "no line", "new lane", "knew line", "nu line", "new lines", "a new line", "noline", "new lion",
        "now line", "neww line", "new lyne", "שורה חדש", "שורות חדשה",
    )
    private val newParagraph = setOf("new paragraph", "פסקה חדשה")
    /** Sends the message (presses the app's send button, or Enter). */
    private val send = setOf(
        "send", "send it", "send that", "send this", "send the message", "send message", "send it now",
        "hit send", "press send", "send now", "and send", "and send it", "send it off", "send the text",
        "go ahead and send", "go ahead and send it", "send send", "send away", "tap send", "click send",
        "שלח", "תשלח", "תשלחי", "שלחי", "לשלוח", "שלח את זה", "תשלח את זה", "תשלחי את זה", "תשלח את ההודעה",
        "שלח את ההודעה", "שלח הודעה", "תשלח הודעה", "תשלח עכשיו", "שלח עכשיו", "ושלח", "ותשלח", "שלחו",
        "תשלחו", "שלח שלח", "תשלח תשלח", "שליחה", "לשלוח את זה", "לשלוח את ההודעה", "סנד",
    )
    /** How the speech model sometimes hears a lone "send" (only as a whole phrase: "sent" is also a word). */
    private val sendMisheard = setOf("sent", "sent it", "sand", "cent", "scent", "zend", "sends", "סנט")
    /** "send" at the very end of dictation, said without a pause: "see you soon send it". */
    private val sendAtEnd = setOf("send", "send it", "send it now", "send now", "send the message", "תשלח", "תשלחי", "תשלח את זה", "תשלחי את זה")
    /** Words that, right before "send", make it part of the sentence ("I'll send", "can you send"). */
    private val sendInSentence = setOf(
        "i", "i'll", "ill", "i'd", "we", "we'll", "you", "you'll", "they", "they'll", "he", "he'll", "she", "she'll",
        "it", "will", "to", "can", "can't", "cant", "cannot", "could", "would", "should", "please", "pls", "plz",
        "don't", "dont", "didn't", "didnt", "won't", "wont", "not", "never", "just", "gonna", "wanna", "let's", "lets",
        "must", "might", "may", "also", "and", "or", "me", "who", "did", "do", "does", "always", "then", "already",
        "אני", "אתה", "את", "הוא", "היא", "אנחנו", "הם", "הן", "אתם", "מי", "כבר", "לא", "רק", "גם", "אם", "תוכל",
        "תוכלי", "אפשר", "בבקשה", "שהוא", "שהיא", "שאתה", "שאת", "מתי", "למה", "איך", "עוד", "אז", "אמא", "אבא",
    )
    private val punctuation = mapOf(
        "question mark" to "?", "exclamation mark" to "!", "exclamation point" to "!", "period" to ".",
        "full stop" to ".", "dot" to ".", "comma" to ",", "colon" to ":", "semicolon" to ";", "dash" to " -",
        "hyphen" to "-", "ellipsis" to "…", "at sign" to "@",
        "סימן שאלה" to "?", "סימן קריאה" to "!", "נקודה" to ".", "פסיק" to ",", "נקודתיים" to ":",
        "מקף" to "-", "שלוש נקודות" to "…",
    )

    /** Spoken at the end of other words, these cancel the phrase ("see you soon, scratch that"). */
    private val cancelEndings = listOf(
        "delete that", "scratch that", "undo that", "never mind", "cancel that", "delete what i said",
        "תמחק את זה", "מחק את זה", "תבטל את זה", "בטל את זה", "תמחקי את זה", "תמחוק את זה",
    )

    private val fillers = listOf(
        "please", "now", "ok", "okay", "no", "oops", "actually", "um", "uh", "can you", "could you", "would you",
        "just", "instead of that",
        "בבקשה", "עכשיו", "יאללה", "אוקיי", "לא", "אופס", "רגע", "אפשר", "תעשה לי טובה",
    )

    /** Words in front of an insert command: "add a question mark", "go to a new line", "תוסיף פסיק". */
    private val insertVerbs = listOf(
        "add a", "add an", "add", "put a", "put an", "put", "insert a", "insert", "type a", "type", "write a",
        "write", "give me a", "start a", "go to a", "go to the", "go to", "make a", "do a", "drop a", "hit",
        "press", "tap", "תוסיף", "תוסיפי", "הוסף", "תשים", "שים", "תכתוב", "כתוב", "תעשה", "תרד", "תעבור",
        "לשורה", "תן",
    )

    private fun withoutInsertVerb(n: String): String {
        for (v in insertVerbs) if (n.startsWith("$v ")) return n.removePrefix("$v ")
        return n
    }

    private val allPhrases: List<String> by lazy {
        (deletePhrase + deleteWord + deleteSentence + deleteAll + undo + restore + newLine + newParagraph + send + sendMisheard + punctuation.keys).toList()
    }

    /**
     * Could [spoken] (still being said) be a whole-phrase command? True for "delete", "delete th",
     * "new", "question" ... so command words aren't flashed in the text field while you talk.
     */
    fun mightBeCommand(spoken: String): Boolean {
        if (startsWithQuote(spoken)) return false
        val n = normalize(spoken)
        if (n.isEmpty()) return false
        val bare = withoutInsertVerb(n)
        val raw = clean(spoken)
        if (raw.isNotEmpty() && (allPhrases.any { it.startsWith(raw) } || closest(raw) != null)) return true
        if (closest(n) != null) return true
        return allPhrases.any { it.startsWith(n) || it.startsWith(bare) } ||
            insertVerbs.any { it.startsWith(n) && n.length >= 3 && it.contains(' ') }
    }

    // First words of spoken punctuation; at the end of the words heard so far they're held back
    // until we know ("question" might become "question mark").
    private val punctuationStarts = setOf("question", "exclamation", "full", "new", "סימן", "שורה", "פסקה", "שלוש")

    /**
     * What to show underlined in the text field for a phrase still being said, or null to keep it
     * out of the field because it sounds like a command.
     */
    fun preview(spoken: String, smart: Boolean): String? {
        val raw = spoken.trim()
        val t = if (smart) trailingEdit(raw)?.first ?: trailingSend(raw) ?: raw else raw
        if (t.isEmpty()) return ""
        if (!smart) return t
        if (startsWithQuote(t)) return spokenPunctuation(t)
        if (mightBeCommand(t)) return null
        if (isTextEdit(t) || VoiceEdits.looksLikeCommand(t, preview = true)) return null
        val words = t.split(Regex("\\s+")).toMutableList()
        while (words.isNotEmpty()) {
            val last = words.last().lowercase().trim { !it.isLetter() }
            if (last.isNotEmpty() && punctuationStarts.any { it.startsWith(last) }) words.removeAt(words.size - 1) else break
        }
        return spokenPunctuation(words.joinToString(" "))
    }

    /** Lowercase and no punctuation. */
    private fun clean(spoken: String): String = spoken.lowercase()
        .replace(Regex("[\\p{P}\\p{S}&&[^@]]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    /** Lowercase, no punctuation, no "please". */
    fun normalize(spoken: String, trimTrailingFillers: Boolean = true): String =
        withoutFillers(clean(spoken), trimTrailingFillers)

    private fun withoutFillers(words: String, trimTrailingFillers: Boolean): String {
        var n = words
        var changed = true
        while (changed && n.isNotEmpty()) {
            changed = false
            for (f in fillers) {
                if (n.equals(f, ignoreCase = true)) { n = ""; changed = true; break }
                if (n.startsWith("$f ", ignoreCase = true)) { n = n.drop(f.length + 1); changed = true }
                if (trimTrailingFillers && n.endsWith(" $f", ignoreCase = true)) { n = n.dropLast(f.length + 1); changed = true }
            }
        }
        return n
    }

    /**
     * A whole phrase that is one command. [lastPhrase] is the latest phrase voice typing added
     * that is still at the end of the text (what "delete that" removes), or null.
     */
    fun match(spoken: String, before: String, lastPhrase: String?): Match? {
        if (startsWithQuote(spoken)) return null
        textCommands(spoken)?.let { return Match(Kind.EDIT_TEXT, editText(before, it)) }
        val stripped = normalize(spoken)
        val raw = clean(spoken)
        if (stripped.isEmpty() && raw.isEmpty()) return null
        // Try as said, without "please"/"no"..., without "add a"..., then close mishearings.
        val forms = listOf(stripped, raw, withoutInsertVerb(stripped)).filter { it.isNotEmpty() }.distinct()
        val n = forms.firstOrNull { isKnown(it) && (it == stripped || it == raw || isInsert(it)) }
            ?: forms.firstNotNullOfOrNull { closest(it) }
            ?: stripped
        val spaces = before.takeLastWhile { it == ' ' }
        return when {
            n in deletePhrase -> Match(
                Kind.DELETE_PHRASE,
                VoiceEdit(lastPhrase?.takeIf { it.isNotBlank() && before.endsWith(it) } ?: lastWord(before), ""),
            )
            n in deleteWord -> Match(Kind.DELETE_WORD, VoiceEdit(lastWord(before), ""))
            n in deleteSentence -> Match(Kind.DELETE_SENTENCE, VoiceEdit(lastSentence(before), ""))
            n in deleteAll -> Match(Kind.DELETE_ALL, VoiceEdit(before, ""))
            n in undo -> Match(
                Kind.UNDO,
                VoiceEdit(lastPhrase?.takeIf { it.isNotBlank() && before.endsWith(it) } ?: lastWord(before), ""),
            )
            n in restore -> Match(Kind.UNDO, VoiceEdit("", ""))
            n in send || n in sendMisheard || raw in sendMisheard -> Match(Kind.SEND, VoiceEdit("", ""))
            n in newLine -> Match(Kind.NEW_LINE, VoiceEdit(spaces, "\n"))
            n in newParagraph -> Match(Kind.NEW_PARAGRAPH, VoiceEdit(spaces, "\n\n"))
            n in punctuation -> Match(Kind.PUNCTUATION, VoiceEdit(spaces, punctuation.getValue(n)))
            cancelEndings.any { n.endsWith(" $it") } -> Match(Kind.CANCEL_PHRASE, VoiceEdit("", ""))
            else -> null
        }
    }

    /**
     * Dictation that ends with "send", said without a long pause ("See you soon. Send.",
     * "on my way send it"): the words to type before sending, or null when it's not that.
     * Never for a question, or when "send" is part of the sentence ("I'll send", "when should I send").
     */
    fun trailingSend(spoken: String): String? {
        val t = spoken.trim()
        if (t.isEmpty() || t.endsWith("?")) return null
        val body = t.trimEnd { it in ".!…" || it.isWhitespace() }
        // "See you soon. Send." / "See you soon, send it": its own sentence or clause at the end.
        val cut = body.indexOfLast { it in ".!?,;:\n…" }
        if (cut >= 0 && normalize(body.substring(cut + 1)) in send) {
            return wordsBeforeSend(body.substring(0, cut + 1))
        }
        // "on my way send it": no pause at all. Only the clearest forms.
        val words = body.split(Regex("\\s+"))
        for (k in 1..3) {
            if (words.size <= k) break
            val tail = clean(words.takeLast(k).joinToString(" "))
            if (tail !in sendAtEnd) continue
            val prev = words[words.size - k - 1].lowercase().replace('’', '\'').trim { !it.isLetter() && it != '\'' }
            if (prev in sendInSentence || prev.isEmpty()) return null
            return wordsBeforeSend(words.dropLast(k).joinToString(" "))
        }
        return null
    }

    /** The words before a trailing "send", without a dangling comma or an "okay," on its own. */
    private fun wordsBeforeSend(before: String): String {
        var b = before.trimEnd { it == ',' || it == ';' || it == ':' || it.isWhitespace() }
        // "See you soon. Okay, send." -> drop the "Okay".
        val lastStop = b.trimEnd { it in ".!…" }.indexOfLast { it in ".!?\n…" }
        val lastBit = b.substring(lastStop + 1)
        if (lastBit.isNotBlank() && normalize(lastBit).isEmpty()) b = b.substring(0, lastStop + 1)
        return b.trimEnd { it == ',' || it == ';' || it == ':' || it.isWhitespace() }
    }

    /**
     * How many 20 ms frames of quiet should end a phrase that is, so far, [spoken]:
     * 0 = the normal pause. A finished command ends after a short pause (180 ms); one that a
     * longer command starts with ("delete that" / "delete that word") waits a little more.
     */
    fun quickEndFrames(spoken: String): Int {
        if (startsWithQuote(spoken)) return 0
        val stripped = normalize(spoken)
        val raw = clean(spoken)
        val forms = listOf(stripped, raw, withoutInsertVerb(stripped)).filter { it.isNotEmpty() }.distinct()
        val n = forms.firstOrNull { it in allPhrases } ?: forms.firstNotNullOfOrNull { closest(it) } ?: return 0
        return if (allPhrases.any { it.startsWith("$n ") }) 15 else 9
    }

    private fun isInsert(n: String) = n in newLine || n in newParagraph || n in punctuation
    private fun isKnown(n: String) = n in allPhrases

    private val sentenceBreak = Regex("""(?<=[.!?…])[ \t]+|(?<=[.!?…]["”’')\]])[ \t]+|[\r\n]+[ \t]*""")
    private val abbreviations = setOf("e.g.", "i.e.", "mr.", "mrs.", "ms.", "dr.", "prof.")
    private val initial = Regex("[A-Za-z]\\.")

    private fun sentenceBreaks(text: String) = sentenceBreak.findAll(text).filter { match ->
        val lastWord = text.substring(0, match.range.first).takeLastWhile { !it.isWhitespace() }
        lastWord.lowercase() !in abbreviations && !initial.matches(lastWord)
    }

    private val editIntroductions = setOf(
        "to", "can", "could", "would", "should", "will", "must", "might", "may", "you", "i", "we", "they", "he", "she",
        "don't", "never", "not", "please", "just", "and", "or", "but", "say", "says", "said", "saying", "read", "words", "quote",
        "אל", "לא", "אמר", "אמרה", "אמרתי", "שתוכל", "תוכל", "אפשר",
    )
    private val correctionLeadIn = Regex("""(?:[ \t]+(?:instead of that|no|oops|actually|okay)[ \t]*[,;]?)+$""", RegexOption.IGNORE_CASE)

    /** Splits an edit from dictation, even if the transcriber omitted the pause. */
    fun trailingEdit(spoken: String): Pair<String, String>? {
        fun hasEdit(phrase: String) = isTextEdit(phrase) || VoiceEdits.isIncompleteReplacement(phrase)
        val body = spoken.trimEnd()
        if (hasEdit(body)) return null
        val separators = sentenceBreaks(body).toList()
        val separated = separators.firstOrNull { hasEdit(body.substring(it.range.last + 1)) }
        val inline = editWord.findAll(body).firstNotNullOfOrNull { token ->
            if (token.value.lowercase() !in editingVerbs) return@firstNotNullOfOrNull null
            val start = token.range.first
            val prefix = body.substring(0, start).trimEnd()
            val left = prefix.replace(correctionLeadIn, "").trimEnd(' ', '\t', ',', ';', ':')
            if (left.isEmpty() || left.last() in openQuotes) return@firstNotNullOfOrNull null
            val prior = editWord.findAll(left).lastOrNull()?.value?.lowercase()?.replace('’', '\'')
            if (left.last() !in ".!?…" && prior in editIntroductions) return@firstNotNullOfOrNull null
            val tail = body.substring(start)
            if (hasEdit(tail)) Triple(start, left, tail) else null
        }
        if (inline != null && (separated == null || inline.first < separated.range.last + 1)) {
            return inline.second to inline.third
        }
        val separator = separated ?: separators.lastOrNull() ?: return null
        val tail = body.substring(separator.range.last + 1)
        if (startsWithQuote(tail)) return null
        val command = normalize(tail)
        if (command in send || command in sendMisheard || command in punctuation ||
            command in newLine || command in newParagraph) return null
        if (separated == null && !isKnown(command) && !VoiceEdits.looksLikeCommand(tail)) return null
        return body.substring(0, separator.range.first) to tail
    }

    /** The last sentence within dictation added in this turn, including its separating space. */
    fun latestDictatedSentence(spoken: String): String {
        val separator = sentenceBreaks(spoken.trimEnd()).lastOrNull() ?: return spoken
        return spoken.substring(separator.range.first)
    }

    private val editWord = Regex("""(?:[0-9]+(?:[.,][0-9]+)+(?![\p{L}\p{N}])|[\p{L}\p{M}\p{N}]+(?:['’\p{Pd}][\p{L}\p{M}\p{N}]+)*)""")
    private val counts = DictatedNumbers.englishSmall.subList(1, 11)
    private val deletions = setOf("delete", "remove", "erase")
    private val hebrewDeletions = setOf("מחק", "מחקי", "תמחק", "תמחקי", "תמחוק", "תוריד")
    private val hebrewChanges = setOf("החלף", "תחליף", "תחליפי", "שנה", "תשנה", "תשני")
    private val editingVerbs = deletions + hebrewDeletions + hebrewChanges + setOf("replace", "change", "write", "type", "put")
    private val textCommand = Regex(
        """(?<!\S)(?:${deleteSentence.sortedByDescending(String::length).joinToString("|", "(?<sentence>", ")")}|""" +
            """(?:${deletions.joinToString("|")}) (?:the word (?<word>${editWord.pattern})|""" +
            """the last (?<count>[1-9][0-9]*|${counts.joinToString("|")}) words?|""" +
            """(?<afterPeriod>(?:everything|all(?: the text)?) after the last (?:period|full stop)))|""" +
            """(?:${hebrewDeletions.joinToString("|")}) (?:את )?המילה (?<heWord>${editWord.pattern})|""" +
            """(?:replace|change) (?<wordLabel>the word )?(?<old>${editWord.pattern}) (?:with|by|to|into) (?:the word )?(?<new>${editWord.pattern})|""" +
            """(?:${hebrewChanges.joinToString("|")}) (?:את )?(?:המילה )?(?<heOld>${editWord.pattern}) [בל][ \p{Pd}]?(?<heNew>${editWord.pattern})|""" +
            """(?:write|type|put) (?:the number )?(?<number>${editWord.pattern}(?: ${editWord.pattern})*?) """ +
            """(?:in (?:digits|numbers|numerals)|as (?:digits|a number|numerals))(?: not in words)?)(?!\S)""",
        RegexOption.IGNORE_CASE,
    )
    private val commandLinks = setOf("", "and", "then", "and then")
    private val relativeTargets = setOf("that", "this", "it")

    fun isTextEdit(spoken: String): Boolean = textCommands(spoken) != null

    /** Recognize a complete sequence of bounded edits and keep replacement spellings as heard. */
    private fun textCommands(spoken: String): List<MatchResult>? {
        if (startsWithQuote(spoken)) return null
        val words = editWord.findAll(spoken).joinToString(" ") { it.value }
        fun parse(text: String): List<MatchResult>? {
            if (text.substringBefore(' ').lowercase() !in editingVerbs) return null
            val matches = textCommand.findAll(text).toList()
            var end = 0
            for (match in matches) {
                val gap = text.substring(end, match.range.first).trim().lowercase()
                if ((end == 0 && gap.isNotEmpty()) || gap !in commandLinks) return null
                if (match.groups["wordLabel"] == null && match.groups["old"]?.value?.lowercase() in relativeTargets) return null
                val number = match.groups["number"]?.value
                if (number != null && DictatedNumbers.exactValue(number) == null) return null
                end = match.range.last + 1
            }
            return matches.takeIf { it.isNotEmpty() && end == text.length }
        }
        // A trailing filler can also be the target, as in "remove the word now".
        val withoutLeadIn = withoutFillers(words, trimTrailingFillers = false)
        return parse(withoutLeadIn) ?: parse(withoutFillers(withoutLeadIn, trimTrailingFillers = true))
    }

    private data class TextChange(val start: Int, val end: Int, val insert: String = "")

    private fun editText(before: String, commands: List<MatchResult>): VoiceEdit {
        var after = before
        var firstChange = before.length
        for (command in commands) {
            fun operand(vararg names: String) = names.firstNotNullOfOrNull { command.groups[it]?.value }
            val word = operand("word", "heWord", "old", "heOld")
            val replacement = operand("new", "heNew")
            val count = operand("count")
            val number = operand("number")
            val change = when {
                command.value.lowercase() in deleteWord -> TextChange(after.length - lastWord(after).length, after.length)
                word != null -> changeWord(after, word, replacement)
                count != null -> removeWords(after, count)
                number != null -> writeNumber(after, checkNotNull(DictatedNumbers.exactValue(number)))
                operand("sentence") != null -> TextChange(after.length - lastSentence(after).length, after.length)
                else -> after.lastIndexOf('.').takeIf { it >= 0 }?.let { TextChange(it + 1, after.length) }
            } ?: continue
            if (change.start < change.end || change.insert.isNotEmpty()) {
                firstChange = minOf(firstChange, change.start)
                after = after.replaceRange(change.start, change.end, change.insert)
            }
        }
        return VoiceEdit(before.substring(firstChange), after.substring(firstChange))
    }

    private fun changeWord(text: String, word: String, replacement: String?): TextChange? {
        val spelling = word.replace('’', '\'')
        val target = editWord.findAll(text).lastOrNull { it.value.replace('’', '\'').equals(spelling, ignoreCase = true) }
            ?: return null
        val start = target.range.first
        val end = target.range.last + 1
        if (replacement != null) {
            val insert = if (target.value.first().isUpperCase()) replacement.replaceFirstChar { it.uppercaseChar() }
            else replacement
            return TextChange(start, end, insert)
        }
        val spaces = text.substring(end).takeWhile { it == ' ' || it == '\t' }.length
        val left = if (spaces == 0 || end + spaces == text.length) beforeHorizontalSpace(text, start) else start
        return TextChange(left, end + spaces)
    }

    private fun removeWords(text: String, count: String): TextChange? {
        val words = editWord.findAll(text).toList()
        val amount = count.toIntOrNull() ?: (counts.indexOf(count.lowercase()) + 1)
        if (amount !in 1..words.size) return null
        val start = beforeHorizontalSpace(text, words[words.size - amount].range.first)
        val end = if (start == 0 || VoiceEdits.endsSentence(text.substring(0, start))) text.length
        else words.last().range.last + 1
        return TextChange(start, end)
    }

    private fun writeNumber(text: String, digits: String): TextChange? {
        val mention = DictatedNumbers.lastMention(text, digits)
            ?: return TextChange(text.length, text.length, VoiceEdits.forInsert(text, digits))
        if (mention.value.none(Char::isLetter)) return null
        return TextChange(mention.range.first, mention.range.last + 1, digits)
    }

    private fun beforeHorizontalSpace(text: String, index: Int): Int =
        index - text.take(index).takeLastWhile { it == ' ' || it == '\t' }.length

    /**
     * A command that [n] is a near-miss of ("delete hat" -> "delete that", "new lane" -> "new line").
     * Only for longer phrases, and the first letter must match, so ordinary words aren't caught.
     */
    fun closest(n: String): String? {
        if (n.length < 6) return null
        var best: String? = null
        var bestD = Int.MAX_VALUE
        for (c in allPhrases) {
            if (c.length < 6 || c[0] != n[0] || kotlin.math.abs(c.length - n.length) > 2) continue
            // "hi send" is "hi" + send, not "hit send": a send must start with the same word.
            if ((c in send || c in sendMisheard) && c.substringBefore(' ') != n.substringBefore(' ')) continue
            val allowed = if (c.length >= 10) 2 else 1
            val d = distance(n, c)
            if (d <= allowed && d < bestD) { best = c; bestD = d }
        }
        return best
    }

    /** Edit distance between two short strings. */
    fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** The last word (with the space in front of it), or trailing spaces if there's no word. */
    fun lastWord(before: String): String {
        val t = before.trimEnd()
        if (t.isEmpty()) return before
        var i = t.length
        while (i > 0 && !t[i - 1].isWhitespace()) i--
        while (i > 0 && t[i - 1] == ' ') i--
        return before.substring(i)
    }

    /** The last sentence (with the space in front of it). */
    fun lastSentence(before: String): String = latestDictatedSentence(before)

    private val standaloneMarks = setOf("dot", "dash", "hyphen", "at sign", "מקף")
    private val inlineMarks = punctuation.filterKeys { it !in standaloneMarks } +
        mapOf("new paragraph" to "\n\n", "new line" to "\n", "פסקה חדשה" to "\n\n", "שורה חדשה" to "\n")
    private val spokenMark = Regex(
        """([ \t]*(?:[.,?!;:…]+[ \t]+)?)(?<![\p{L}\p{M}\p{N}'’\p{Pd}])""" +
            inlineMarks.keys.joinToString("|", "(", ")") { Regex.escape(it) } +
            """(?![\p{L}\p{M}\p{N}\p{Pd}]|['’][\p{L}\p{M}])([.,?!;:…]*)""",
        RegexOption.IGNORE_CASE,
    )
    private val wordBeforeMark = Regex("""[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)?$""")
    private val openQuotes = "\"“‘'«"
    private val closeQuotes = "\"”’'»"
    fun startsWithQuote(text: String): Boolean = text.trimStart().firstOrNull()?.let { it in openQuotes } == true
    private val sentenceInitial = Regex("""^[ \t\r\n]*["“‘]?(?<letter>[a-z])""")
    private val literalMarkIntroductions = setOf(
        "a", "an", "the", "this", "that", "each", "every", "any", "another", "your", "my", "our", "their",
        "his", "her", "its", "which", "what", "missing", "extra", "double",
        "word", "called", "named", "say", "saying", "said", "type", "typed", "write", "wrote",
        "המילה", "כל", "אותה", "איזו",
    )
    private val periodModifiers = setOf(
        "trial", "grace", "notice", "billing", "waiting", "probation", "probationary", "incubation",
        "recovery", "transition", "reporting", "pay", "school", "class", "menstrual",
        "long", "short", "brief", "extended", "entire", "whole", "same", "time",
    )
    private val numberedPeriod = Regex(
        """\b(?:the|a|this|that|my|your|his|her|our|their|its)\s+(?:first|second|third|fourth|last|final|\d+(?:st|nd|rd|th)?)$""",
        RegexOption.IGNORE_CASE,
    )
    private val periodContinuation = Regex(
        """^\s*[,;:]?\s*(?:of|for|during|between|before|after|under|in|at|with|without|since|until|which|that|when|where|is|was|lasts?|ended|ends|starts?|begins?)\b""",
        RegexOption.IGNORE_CASE,
    )
    // The following words can start a new thought even if the transcript supplies no punctuation.
    private val afterSpokenPeriod = Regex(
        """^(?:i|you|he|she|it|we|they|there|this|these|those|the|a|an|my|your|our|their|please|thanks?|see|let['’]s|let me|""" +
            """call|tell|send|remember|have|take|keep|make|come|also|now|next|then|and then|but|however|if|today|tomorrow|later|""" +
            """what|who|why|how|can you|could you|are you|do you|good (?:morning|night)|""" +
            """אני|אתה|את|אנחנו|הוא|היא|הם|הן|זה|זאת|תודה|בבקשה|עכשיו|אבל|ואז|נתראה|להתראות|אחר כך)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val hebrewPeriodContinuation = Regex("""^\s*[,;:]?\s*(?:אחת|קטנה|גדולה|חשובה|של|על)\b""")
    private val capitalizedSentenceStart = Regex("""^[A-Z][a-z]+\s+\p{L}""")

    private fun isSpokenMark(text: String, match: MatchResult, word: String): Boolean {
        val start = match.groups[2]!!.range.first
        val end = match.groups[2]!!.range.last + 1
        val before = text.substring(0, start).trimEnd()
        val after = text.substring(end)
        if (before.lastOrNull()?.let { it in openQuotes } == true) return false

        val separator = match.groupValues[1]
        val left = before.trimEnd { it.isWhitespace() || it in ".,?!;:…" }
        val previous = wordBeforeMark.find(left)?.value?.lowercase().orEmpty()
        val separateSentence = separator.any { it in ".?!…" }
        if (!separateSentence && previous in literalMarkIntroductions) return false
        if (word != "period" && word != "נקודה") return true
        if (word == "period" && !separateSentence && (previous in periodModifiers || numberedPeriod.containsMatchIn(left))) return false
        if (word == "period" && periodContinuation.containsMatchIn(after)) return false
        if (word == "נקודה" && hebrewPeriodContinuation.containsMatchIn(after)) return false

        val next = text.substring(match.range.last + 1)
        val following = next.trimStart()
        return separateSentence || match.groupValues[3].any { it in ".?!…" } ||
            following.isEmpty() || next.trimStart(' ', '\t').firstOrNull()?.let { it in "\r\n" } == true ||
            next.firstOrNull()?.let { it in closeQuotes } == true ||
            afterSpokenPeriod.containsMatchIn(following) || capitalizedSentenceStart.containsMatchIn(following)
    }

    fun spokenPunctuation(text: String): String {
        var copied = 0
        var capitalize = false
        val resolved = buildString {
            fun appendWords(words: String) {
                val letter = if (capitalize) sentenceInitial.find(words)?.groups?.get("letter") else null
                append(if (letter == null) words else words.replaceRange(letter.range, letter.value.uppercase()))
            }
            for (mark in spokenMark.findAll(text)) {
                val word = mark.groupValues[2].lowercase()
                if (!isSpokenMark(text, mark, word)) continue
                val symbol = inlineMarks.getValue(word)
                appendWords(text.substring(copied, mark.range.first))
                append(symbol)
                copied = mark.range.last + 1
                if (text.getOrNull(copied)?.isLetterOrDigit() == true && !symbol.endsWith('\n')) append(' ')
                capitalize = symbol.length == 1 && symbol[0] in ".?!…"
            }
            appendWords(text.substring(copied))
        }
        return resolved.replace(Regex(" +\n"), "\n").replace(Regex("\n +"), "\n").replace(Regex(" {2,}"), " ").trim(' ')
    }
}
