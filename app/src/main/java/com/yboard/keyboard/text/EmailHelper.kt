package com.yboard.keyboard.text

/** Suggestions for email boxes: the usual endings like "@gmail.com" and ".co.il". */
object EmailHelper {

    /** [text] is typed, after removing [replace] (the part of it already typed). */
    data class Chip(val text: String, val replace: String = "")

    val DOMAINS = listOf("gmail.com", "walla.co.il", "hotmail.com", "outlook.com", "yahoo.com", "icloud.com")

    /** The address being typed: the text after the last space/comma before the cursor. */
    fun token(before: String): String = before.takeLastWhile { !it.isWhitespace() && it != ',' && it != ';' }

    /**
     * Stands in front of the box's text for the local model, which otherwise reads a name as the start of a message.
     * In English an address can follow as well as a name, so no example names there: they make addresses worse.
     */
    fun hint(language: String): String = if (language == "he") "אנשי קשר: דוד כהן, שרה לוי, " else "Contact: "

    /** A swiped [word] as an address has it: "dana" for Dana or Dana's. Contacts are found that way too. */
    fun plain(word: String): String = word.lowercase().removeSuffix("'s")

    /**
     * Whether [next] goes on with the address that ends in [last], so without a space in between: after a dot, with a digit,
     * and on a [webPage], where the box takes nothing but an address. Anything else is the next name, as in "dana levi".
     */
    fun sameAddress(last: Char, next: Char, webPage: Boolean): Boolean =
        last == '.' || next.isDigit() || webPage && last !in ",;" && next <= '\u007F'

    /**
     * Three strip slots [left, middle, right] (null = empty) for the address being typed.
     * The middle one is the best guess.
     */
    fun chips(token: String): List<Chip?> {
        // Hebrew letters are a name you're looking for, not the start of an address.
        if (token.isEmpty() || token.any { it > '\u007F' }) return listOf(null, null, null)
        val at = token.indexOf('@')
        if (at < 0) return listOf(Chip("@walla.co.il"), Chip("@gmail.com"), Chip("@hotmail.com"))
        val domain = token.substring(at + 1)
        val matches = DOMAINS.filter { it.startsWith(domain, ignoreCase = true) && !it.equals(domain, ignoreCase = true) }
        if (domain.isNotEmpty() && matches.isNotEmpty() || domain.isEmpty()) {
            val m = if (domain.isEmpty()) DOMAINS else matches
            return listOf(m.getOrNull(1)?.let { Chip(it, domain) }, Chip(m[0], domain), m.getOrNull(2)?.let { Chip(it, domain) })
        }
        if (!domain.contains('.')) return listOf(Chip(".co.il"), Chip(".com"), Chip(".net"))
        return listOf(null, null, null)
    }
}
