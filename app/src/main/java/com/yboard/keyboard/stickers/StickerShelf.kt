package com.yboard.keyboard.stickers

import com.yboard.keyboard.text.EmojiSearch

/** Everything the sticker screen shows, as it was read from the phone last. */
class StickerShelf(
    val mine: List<Sticker>,
    val packs: List<StickerPack>,
    /** WhatsApp's, or null when you haven't chosen its folder. */
    val whatsApp: List<Sticker>?,
    /** WhatsApp's are still being looked for. */
    val reading: Boolean = false,
) {
    /** Whether [other] has the same stickers. */
    fun isLike(other: StickerShelf?) = other != null && content() == other.content()
    private fun content() = listOf(mine.map { it.path }, packs.flatMap { it.stickers }.map { it.path }, whatsApp?.map { it.path }, reading)

    /** After [sticker] was removed, and its pack with it. */
    fun without(sticker: Sticker) = StickerShelf(mine.filter { it.path != sticker.path },
        packs.filter { pack -> pack.stickers.none { it.path == sticker.path } }, whatsApp?.filter { it.path != sticker.path }, reading)

    /**
     * The stickers for [query]: first the ones you made from a text with these words, then the ones of packs, by the
     * emoji they stand for or by the name of their pack. WhatsApp's have no words to find them by.
     */
    fun search(query: String): List<Sticker> {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        fun String.hasAll() = lowercase().let { text -> words.all { it in text } }
        val meant = EmojiSearch.search(query).withIndex().associate { plain(it.value) to it.index }
        val byEmoji = packs.flatMap { it.stickers }.mapNotNull { sticker -> meant[plain(sticker.emoji)]?.let { it to sticker } }
        return (mine.filter { it.text.hasAll() } + byEmoji.sortedBy { it.first }.map { it.second } +
            packs.filter { it.title.hasAll() }.flatMap { it.stickers }).distinct()
    }

    /** Without the skin tone, and without the mark that only asks for the colored version. */
    private fun plain(emoji: String): String = buildString {
        for (code in emoji.codePoints()) if (code != 0xFE0F && code !in 0x1F3FB..0x1F3FF) appendCodePoint(code)
    }
}
