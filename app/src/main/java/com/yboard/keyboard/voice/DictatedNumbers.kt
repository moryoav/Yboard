package com.yboard.keyboard.voice

/** Converts spoken cardinal quantities without reformatting dates, codes or existing digits. */
internal object DictatedNumbers {
    val englishSmall = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
        "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    val englishTens = mapOf(
        "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50,
        "sixty" to 60, "seventy" to 70, "eighty" to 80, "ninety" to 90,
    )
    private val scales = mapOf("trillion" to 1_000_000_000_000L, "billion" to 1_000_000_000L,
        "million" to 1_000_000L, "thousand" to 1_000L)
    private const val space = "[ \\t]+"
    private const val word = "\\p{L}\\p{M}\\p{N}_"
    private const val left = "(?<![$word\\p{Pd}])(?<![$word]['’])"
    private const val right = "(?![$word]|['’\\p{Pd}][$word])"
    private val unit = englishSmall.subList(1, 10).joinToString("|")
    private val tens = englishTens.keys.joinToString("|")
    private val underHundred = "(?:(?:$tens)(?:[ \\t-]+(?:$unit))?|${englishSmall.joinToString("|")}|[0-9]{1,2})"
    private val hundreds = "(?:$unit|a|[1-9])${space}hundred(?:$space(?:and$space)?$underHundred)?"
    private val group = "(?:$hundreds|$underHundred|[0-9]{3})"
    private val scaleGroups = scales.keys.toList().mapIndexed { index, scale ->
        val smaller = scales.keys.drop(index + 1).joinToString("") { "(?:$space(?:$group|a)$space$it)?" }
        "(?:$group|a)$space$scale$smaller(?:$space(?:and$space)?$group)?"
    }.joinToString("|")
    private const val written = "(?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)(?:\\.[0-9]+)?"
    private val decimalDigit = "(?:${englishSmall.take(10).joinToString("|")}|[0-9]+)"
    private val english = Regex(
        "$left(?<sign>(?:minus|negative)$space|[-+])?(?<integer>$scaleGroups|$hundreds|$written|$underHundred)" +
            "(?:${space}point$space(?<decimal>$decimalDigit(?:$space$decimalDigit)*))?$right(?![.,][0-9])",
        RegexOption.IGNORE_CASE,
    )
    private val englishToken = Regex("[ \\t-]+")
    private val numericWord = "(?:${englishSmall.joinToString("|")}|$tens|hundred|${scales.keys.joinToString("|")}|[0-9]+)"
    private val previousNumber = Regex("$left$numericWord$space$", RegexOption.IGNORE_CASE)
    private val nextNumber = Regex("^$space$numericWord(?![$word])", RegexOption.IGNORE_CASE)
    private val literalNumber = Regex("""\b(?:the words?|called|named)\s+$""", RegexOption.IGNORE_CASE)
    private val oneAsPronoun = Regex("""\b(?:the|which|this|that|any|every|each|no|only|one by)\s+$""", RegexOption.IGNORE_CASE)
    private val oneAsPhrase = Regex("""^\s+(?:of|another|by one)\b""", RegexOption.IGNORE_CASE)
    private val bareHour = Regex("""\bat\s+$""", RegexOption.IGNORE_CASE)
    private val hourFollows = Regex("""^\s*(?:[.!?…,;:]|$|today\b|tomorrow\b|tonight\b|[ap]\.?\s*m\b)""", RegexOption.IGNORE_CASE)

    private val hebrewSmall = listOf(
        "אפס", "אחד אחת", "שניים שניים שתיים שתים שני שתי", "שלוש שלושה שלושת", "ארבע ארבעה ארבעת",
        "חמש חמישה חמשת", "שש שישה ששת", "שבע שבעה שבעת", "שמונה שמונת", "תשע תשעה תשעת", "עשר עשרה עשרת",
    ).flatMapIndexed { number, forms -> forms.split(' ').map { it to number } }.toMap()
    private val hebrewTens = listOf("עשרים", "שלושים", "ארבעים", "חמישים", "שישים", "שבעים", "שמונים", "תשעים")
        .mapIndexed { index, text -> text to (index + 2) * 10 }.toMap()
    private val hebrewScale = mapOf("אלף" to 1_000L, "אלפים" to 1_000L, "מיליון" to 1_000_000L,
        "מיליונים" to 1_000_000L, "מיליארד" to 1_000_000_000L, "מיליארדים" to 1_000_000_000L)
    private val hebrewUnit = hebrewSmall.filterValues { it in 1..9 }.keys.joinToString("|")
    private val hebrewTeen = "(?:$hebrewUnit)$space(?:עשר|עשרה)"
    private val hebrewDecade = "(?:${hebrewTens.keys.joinToString("|")})(?:${space}ו?(?:$hebrewUnit))?"
    private val hebrewBelowHundred = "(?:$hebrewTeen|$hebrewDecade|${hebrewSmall.keys.joinToString("|")}|[0-9]{1,2})"
    private val hebrewHundreds = "(?:מאתיים|מאה|(?:$hebrewUnit|[3-9])${space}מאות)(?:${space}ו?$hebrewBelowHundred)?"
    private val hebrewGroup = "(?:$hebrewHundreds|$hebrewBelowHundred|[0-9]{3})"
    private val hebrewThousands = "(?:(?:$hebrewGroup)$space(?:אלף|אלפים)|אלפיים|אלף)"
    private val hebrew = Regex(
        "$left(?:" +
            "(?:$hebrewGroup)$space(?:מיליארד|מיליארדים)(?:$space(?:$hebrewGroup)$space(?:מיליון|מיליונים))?" +
            "(?:${space}ו?$hebrewThousands)?(?:${space}ו?$hebrewGroup)?|" +
            "(?:$hebrewGroup)$space(?:מיליון|מיליונים)(?:${space}ו?$hebrewThousands)?(?:${space}ו?$hebrewGroup)?|" +
            "$hebrewThousands(?:${space}ו?$hebrewGroup)?|$hebrewHundreds|$hebrewTeen|$hebrewDecade)$right",
    )

    fun format(text: String): String {
        val formatted = english.replace(text) { match ->
            if (match.value.none(Char::isLetter)) return@replace match.value
            val before = text.substring(0, match.range.first)
            val after = text.substring(match.range.last + 1)
            val value = englishValue(match)
            val one = match.value.equals("one", ignoreCase = true)
            if (previousNumber.containsMatchIn(before) || nextNumber.containsMatchIn(after) ||
                literalNumber.containsMatchIn(before) ||
                one && (oneAsPronoun.containsMatchIn(before) || oneAsPhrase.containsMatchIn(after)) ||
                (value.toIntOrNull() ?: 0) in 1..12 && bareHour.containsMatchIn(before) && hourFollows.containsMatchIn(after)) {
                match.value
            } else value
        }
        return hebrew.replace(formatted) { hebrewValue(it.value) }
    }

    fun exactValue(text: String): String? = english.matchEntire(text)?.let(::englishValue)
        ?: hebrew.matchEntire(text)?.let { hebrewValue(it.value) }

    /** The latest mention of the requested amount, even if it already uses digits. */
    fun lastMention(text: String, digits: String): MatchResult? =
        sequenceOf(english.findAll(text).filter { englishValue(it) == digits },
            hebrew.findAll(text).filter { hebrewValue(it.value) == digits })
            .flatMap { it }.maxByOrNull { it.range.first }

    private fun englishValue(match: MatchResult): String {
        val number = match.groups["integer"]!!.value
        var total = 0L
        var group = 0L
        val integer = if (number.none(Char::isLetter)) number.replace(",", "") else {
            for (token in number.lowercase().split(englishToken)) {
                when (token) {
                    "and" -> Unit
                    "a" -> group += 1
                    "hundred" -> group *= 100
                    in scales -> { total += group * scales.getValue(token); group = 0 }
                    else -> group += token.toLongOrNull() ?: (englishTens[token] ?: englishSmall.indexOf(token)).toLong()
                }
            }
            (total + group).toString()
        }
        val fraction = match.groups["decimal"]?.value?.lowercase()?.split(englishToken)?.joinToString("") {
            if (it.first().isDigit()) it else englishSmall.indexOf(it).toString()
        }
        val sign = match.groups["sign"]?.value
        return (if (sign == null || sign == "+") sign.orEmpty() else "-") + integer +
            (fraction?.let { ".$it" } ?: "")
    }

    private fun hebrewValue(number: String): String {
        var total = 0L
        var group = 0L
        for (part in number.split(englishToken)) {
            val token = part.removePrefix("ו")
            when (token) {
                "מאה" -> group += 100
                "מאתיים" -> group += 200
                "מאות" -> group *= 100
                "אלפיים" -> total += 2000
                in hebrewScale -> { total += group.coerceAtLeast(1) * hebrewScale.getValue(token); group = 0 }
                else -> group += token.toLongOrNull() ?: (hebrewTens[token] ?: hebrewSmall.getValue(token)).toLong()
            }
        }
        return (total + group).toString()
    }
}
