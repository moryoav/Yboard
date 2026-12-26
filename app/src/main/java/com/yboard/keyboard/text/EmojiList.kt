package com.yboard.keyboard.text

/** Who the emoji of a person shows. */
enum class EmojiPerson { ANY, WOMAN, MAN }

/** How emoji of people and hands look. [tone]: 0 = yellow, 1 to 5 = light to dark skin. */
data class EmojiLook(val tone: Int = 0, val person: EmojiPerson = EmojiPerson.ANY)

/**
 * The emoji this phone can draw, in the order of the emoji screen.
 *
 * [lines] come from `assets/emoji/keywords.tsv`. A title row opens each category: "#", its icon and its
 * title in English and Hebrew. Every other row is an emoji with its English and its Hebrew keywords; the
 * first keyword is its name. [canDraw] says no to emoji that are newer than the phone.
 */
class EmojiList(lines: Sequence<String>, private val canDraw: (String) -> Boolean) {

    class Entry(val emoji: String, val en: List<String>, val he: List<String>)

    /** People are in [emoji] once: the woman and the man are among the [options] of the person. */
    class Category(val icon: String, val en: String, val he: String, val emoji: List<String>)

    val entries: List<Entry>
    val categories: List<Category>

    private val byKey: Map<String, String>
    /** A person -> the same as a person, a woman and a man. */
    private val people = HashMap<String, Map<EmojiPerson, String>>()
    /** A woman or a man -> the person. */
    private val personOf = HashMap<String, String>()

    init {
        val all = ArrayList<Entry>()
        val titles = ArrayList<Pair<List<String>, Int>>()
        for (line in lines) {
            val parts = line.split('\t')
            if (parts[0] == "#") titles.add(parts to all.size)
            else if (parts.size > 1 && canDraw(parts[0])) all.add(Entry(parts[0], words(parts[1]), words(parts.getOrElse(2) { "" })))
        }
        entries = all
        byKey = all.associate { key(it.emoji) to it.emoji }
        for (e in all) {
            val (who, text) = whoAndPerson(e.emoji) ?: continue
            val person = byKey[key(text)] ?: continue  // this phone has no picture for just a person
            personOf[e.emoji] = person
            people[person] = people[person].orEmpty() + mapOf(EmojiPerson.ANY to person, who to e.emoji)
        }
        categories = titles.mapIndexed { i, (title, start) ->
            val end = titles.getOrNull(i + 1)?.second ?: all.size
            Category(title[1], title[2], title[3], all.subList(start, end).map { it.emoji }.filter { it !in personOf })
        }
    }

    private fun words(s: String) = s.split('|').filter { it.isNotBlank() }

    /** [emoji] in the look the user chose. A woman stays a woman and a man stays a man. */
    fun withLook(emoji: String, look: EmojiLook): String =
        toned(people[emoji]?.get(look.person) ?: emoji, look.tone)

    /**
     * The versions of [emoji] to choose from: a row for the person, the woman and the man, each with the
     * skin tones. An emoji without versions gives one row with just itself.
     */
    fun options(emoji: String): List<List<String>> {
        val plain = byKey[key(emoji)] ?: return listOf(listOf(emoji))
        val who = people[personOf[plain] ?: plain]
        val rows = (who?.let { EmojiPerson.entries.mapNotNull(it::get) } ?: listOf(plain))
            .map { person -> (0..DARKEST).map { toned(person, it) }.distinct() }
        return if (rows.all { it.size == 1 }) listOf(rows.flatten()) else rows
    }

    fun hasOptions(emoji: String): Boolean {
        val plain = byKey[key(emoji)] ?: return false
        return plain in people || plain in personOf || takesTone(plain)
    }

    /** The look after choosing [emoji]. What this emoji has no versions of stays as it is in [look]. */
    fun lookOf(emoji: String, look: EmojiLook): EmojiLook {
        val plain = byKey[key(emoji)] ?: return look
        val who = people[personOf[plain] ?: plain]?.entries?.firstOrNull { it.value == plain }?.key
        return EmojiLook(if (takesTone(plain)) tone(emoji) else look.tone, who ?: look.person)
    }

    private fun takesTone(plain: String) = toned(plain, 1) != plain

    /** [emoji] with a skin tone, or as it is if this phone has no picture for that. */
    private fun toned(emoji: String, tone: Int): String {
        val toned = withTone(emoji, tone)
        return if (toned == emoji || canDraw(toned)) toned else emoji
    }

    companion object {
        const val DARKEST = 5
        private const val FIRST_TONE = 0x1F3FB
        private const val HANDSHAKE = 0x1F91D
        private const val PERSON = "\uD83E\uDDD1"
        private const val WOMAN = "\uD83D\uDC69"
        private const val MAN = "\uD83D\uDC68"
        private const val JOINER = "\u200D"
        /** Asks for the picture instead of the plain character; a skin tone takes its place. */
        private const val AS_PICTURE = '\uFE0F'

        /** Code points that a skin tone can follow (Unicode's Emoji_Modifier_Base). */
        private val toneable: List<IntRange> = (
            "261d 26f9 270a-270d 1f385 1f3c2-1f3c4 1f3c7 1f3ca-1f3cc 1f442-1f443 1f446-1f450 1f466-1f478 1f47c " +
                "1f481-1f483 1f485-1f487 1f48f 1f491 1f4aa 1f574-1f575 1f57a 1f590 1f595-1f596 1f645-1f647 " +
                "1f64b-1f64f 1f6a3 1f6b4-1f6b6 1f6c0 1f6cc 1f90c 1f90f 1f918-1f91f 1f926 1f930-1f939 1f93c-1f93e " +
                "1f977 1f9b5-1f9b6 1f9b8-1f9b9 1f9bb 1f9cd-1f9cf 1f9d1-1f9dd 1fac3-1fac5 1faf0-1faf8"
            ).split(' ').map { range -> range.split('-').map { it.toInt(16) }.let { it.first()..it.last() } }

        private fun isTone(codePoint: Int) = codePoint in FIRST_TONE until FIRST_TONE + DARKEST

        /** [emoji] (without a tone) with every hand and person in it in this skin tone. */
        fun withTone(emoji: String, tone: Int): String {
            if (tone !in 1..DARKEST) return emoji
            val out = StringBuilder()
            var i = 0
            while (i < emoji.length) {
                val c = emoji.codePointAt(i)
                i += Character.charCount(c)
                out.appendCodePoint(c)
                // Between two people the handshake is only a sign that they hold hands.
                if (toneable.none { c in it } || (c == HANDSHAKE && JOINER in emoji)) continue
                out.appendCodePoint(FIRST_TONE + tone - 1)
                if (i < emoji.length && emoji[i] == AS_PICTURE) i++
            }
            return out.toString()
        }

        /** The skin tone in [emoji], 0 if there is none. */
        fun tone(emoji: String): Int = emoji.codePoints().filter(::isTone).findFirst().orElse(FIRST_TONE - 1) - FIRST_TONE + 1

        /** The same for an emoji and all its skin tones. */
        private fun key(emoji: String): String = buildString {
            emoji.codePoints().filter { !isTone(it) && it != AS_PICTURE.code }.forEach { appendCodePoint(it) }
        }

        /** For a woman or a man: which one, and the emoji without saying so. */
        private fun whoAndPerson(emoji: String): Pair<EmojiPerson, String>? = when {
            "$JOINER\u2640" in emoji -> EmojiPerson.WOMAN to emoji.replace("$JOINER\u2640", "")
            "$JOINER\u2642" in emoji -> EmojiPerson.MAN to emoji.replace("$JOINER\u2642", "")
            emoji.startsWith(WOMAN + JOINER) -> EmojiPerson.WOMAN to PERSON + emoji.removePrefix(WOMAN)
            emoji.startsWith(MAN + JOINER) -> EmojiPerson.MAN to PERSON + emoji.removePrefix(MAN)
            else -> null
        }
    }
}
