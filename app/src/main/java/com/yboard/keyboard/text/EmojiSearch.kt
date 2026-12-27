package com.yboard.keyboard.text

import android.content.Context
import android.graphics.Paint

/** Finds emoji by English and Hebrew words, using Unicode CLDR keywords and a list of everyday words. */
object EmojiSearch {
    /** The most-used emoji (roughly Unicode's emoji frequency ranking), most popular first. */
    private val popularity: Map<String, Int> = (
        "😂 ❤️ 🤣 👍 😭 🙏 😘 🥰 😍 😊 🎉 😁 💕 🥺 😅 🔥 ☺️ 🤦 ♥️ 🤷 🙄 😆 🤗 😉 🎂 🤔 👏 🙂 😳 🥳 " +
            "😎 👌 💜 😔 💪 ✨ 💖 👀 😋 😏 😢 👉 💗 😩 💯 🌹 💞 🎈 💙 😃 😡 💐 😜 🙈 🤞 😄 🤤 🙌 🤪 ❣️ " +
            "😀 💋 💀 👇 💔 😌 💓 🤩 🙃 😬 😱 😴 🤭 😐 🌞 😒 😇 🌸 😈 🎶 ✌️ 🎊 🥵 😞 💚 ☀️ 🖤 💰 😚 👑 " +
            "🎁 💥 🙋 ☹️ 😑 🥴 👈 💩 ✅ 👋 🤍 🧡 💛 🤎"
        ).split(' ').filter { it.isNotBlank() }.withIndex().associate { it.value to it.index }

    /** All emoji of this phone, or null as long as [load] has not finished. */
    @Volatile var list: EmojiList? = null
        private set
    /** Everyday word or two -> the emoji people mean by it (`assets/emoji/words.tsv`). */
    @Volatile private var byWord: Map<String, String> = emptyMap()
    /** Words that only look like one of [byWord] with a prefix or an ending. */
    @Volatile private var notWords: Set<String> = emptySet()
    @Volatile private var kaomoji: List<String>? = null
    private val glyphPaint by lazy { Paint() }

    /** Call off the main thread. */
    @Synchronized
    fun load(context: Context) {
        if (list != null) return
        list = try {
            readWords(context)
            open(context, "keywords.tsv").useLines { EmojiList(it, glyphPaint::hasGlyph) }
        } catch (e: Exception) {
            EmojiList(emptySequence()) { false }
        }
    }

    private fun open(context: Context, file: String) = context.assets.open("emoji/$file").bufferedReader(Charsets.UTF_8)

    /** Rows: an emoji, its English words, its Hebrew words. The row "-" holds [notWords]. */
    private fun readWords(context: Context) {
        val words = HashMap<String, String>()
        open(context, "words.tsv").forEachLine { line ->
            val parts = line.split('\t')
            val row = parts.drop(1).flatMap { it.split('|') }.filter { it.isNotEmpty() }
            if (parts[0] == "-") notWords = row.toSet()
            else if (glyphPaint.hasGlyph(parts[0])) row.forEach { words[it] = parts[0] }
        }
        byWord = words
    }

    /** [emoji] in the look the user chose for people and hands. */
    fun withLook(emoji: String, look: EmojiLook): String = list?.withLook(emoji, look) ?: emoji

    /** The emoji for the last word or two of [text] ("so happy" -> 😊, "מזל טוב!" -> 🎉), or null. */
    fun forText(text: String): String? {
        val words = text.trimEnd(' ').takeLast(60).split(' ', '\n').takeLast(2).map(::plain)
        return forWord(words.joinToString(" ")) ?: forWord(words.last())
    }

    private fun plain(word: String) = word.trim { it in ".,!?;:…()\"“”„״'’׳" }.lowercase()
        .replace('’', '\'').replace('׳', '\'').filter { it != '"' && it != '״' }

    /** As it is in the list, in the plural ("pizzas") or with ה, ו, ב or ל before it ("הפיצה"). */
    private fun forWord(word: String): String? {
        if (word in notWords) return null
        byWord[word]?.let { return it }
        if (word.length < 4) return null
        return when {
            word[0] in "הובל" -> byWord[word.drop(1)]
            word.endsWith("ies") -> byWord[word.dropLast(3) + "y"] ?: byWord[word.dropLast(1)]
            word.endsWith("es") && word.dropLast(2).endsWithAny("s", "x", "z", "ch", "sh", "o") -> byWord[word.dropLast(2)]
            word.endsWith("s") -> byWord[word.dropLast(1)]
            else -> null
        }
    }

    private fun String.endsWithAny(vararg ends: String) = ends.any(::endsWith)

    val isLoaded: Boolean get() = list != null

    fun search(query: String, limit: Int = 40): List<String> {
        val q = query.trim().lowercase()
        val all = list?.entries ?: return emptyList()
        if (q.isEmpty()) return emptyList()
        // Rank: how well a keyword matches, then whether the emoji's own name has the word,
        // then shorter (simpler) names first — so "heart" gives ❤️ before 💘.
        data class Hit(val emoji: String, val score: Int, val nameLen: Int, val order: Int)
        val hits = ArrayList<Hit>()
        all.forEachIndexed { order, e ->
            var best = Int.MAX_VALUE
            for ((i, k) in (e.en + e.he).withIndex()) {
                val isName = i == 0 || i == e.en.size
                val s = when {
                    k == q -> if (isName) 0 else 10
                    k.startsWith(q) -> if (isName) 20 else 30
                    k.split(' ', ':', '-').any { it.startsWith(q) } -> 40
                    q.length >= 3 && k.contains(q) -> 60
                    else -> continue
                }
                if (s < best) best = s
            }
            if (best == Int.MAX_VALUE) return@forEachIndexed
            // Compare names in the language being typed only.
            val hebrewQuery = q.any { it in '֐'..'׿' }
            val names = listOfNotNull(if (hebrewQuery) e.he.firstOrNull() else e.en.firstOrNull())
            val nameWords = names.flatMap { it.split(' ', ':', '-') }
            val bonus = when {
                nameWords.any { it == q } -> 6
                nameWords.any { it.startsWith(q) } -> 3
                else -> 0
            }
            val nameLen = names.minOfOrNull { it.length } ?: 99
            hits.add(Hit(e.emoji, best - bonus, nameLen, order))
        }
        val found = hits.sortedWith(compareBy<Hit>({ it.score }, { popularity[it.emoji] ?: 999 }, { it.nameLen }, { it.order }))
            .map { it.emoji }
        // For an everyday word, what people mean by it goes first ("love" -> ❤️, not 🏩).
        return (listOfNotNull(forWord(q.replace('’', '\'').replace('׳', '\''))) + found).distinct().take(limit)
    }

    /** What a Hebrew [query] is in English, best first ("חתול" -> cat): the words that the same emoji have, and no others. */
    fun inEnglish(query: String): List<String> {
        val entries = list?.entries ?: return emptyList()
        val word = query.trim()
        if (word.none { it in 'א'..'ת' }) return emptyList()
        return sequenceOf(word, word.removeSuffix("ים").removeSuffix("ות")).map { english(it, entries) }.firstOrNull { it.isNotEmpty() }.orEmpty()
    }

    private fun english(hebrew: String, entries: List<EmojiList.Entry>): List<String> {
        val all = HashMap<String, Int>()
        val shared = HashMap<String, Int>()
        var hits = 0
        for (entry in entries) {
            val hit = entry.he.any { it == hebrew || hebrew in it.split(' ') }
            if (hit) hits++
            for (word in entry.en.flatMap { it.split(' ', ':', '-') }.toSet()) {
                all.merge(word, 1, Int::plus)
                if (hit) shared.merge(word, 1, Int::plus)
            }
        }
        val scores = shared.mapValuesTo(HashMap()) { (word, both) -> both.toFloat() / (hits + all.getValue(word) - both) }
        // The everyday words for the same emoji count too.
        byWord[hebrew]?.let { emoji ->
            byWord.forEach { (word, other) -> if (other == emoji && word.none { it in 'א'..'ת' }) scores.merge(word, 0.3f, Float::plus) }
        }
        val best = scores.values.maxOrNull() ?: return emptyList()
        return scores.filterValues { it >= maxOf(0.3f, best * 0.6f) }.entries.sortedWith(compareBy({ -it.value }, { it.key })).map { it.key }
    }

    /** Kaomoji from `assets/emoji/kaomoji.txt` (lines starting with '#' are category titles). */
    fun kaomoji(context: Context): List<String> {
        kaomoji?.let { return it }
        val list = try {
            open(context, "kaomoji.txt").useLines { lines ->
                lines.map { it.trimEnd() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
            }
        } catch (e: Exception) {
            emptyList()
        }
        kaomoji = list
        return list
    }
}
