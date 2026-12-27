package com.yboard.keyboard.stickers

import android.content.Context
import android.net.Uri
import com.yboard.keyboard.settings.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** One sticker. [path] is its place in the folder of stickers, and how the recently used ones are remembered. */
class Sticker(
    val path: String,
    /** What you made it from. */
    val text: String = "",
    /** What it stands for in its pack. */
    val emoji: String = "",
    /** Where WhatsApp has it. It is copied to [path] when you use it. */
    val source: Uri? = null,
)

/** A pack you added. */
class StickerPack(val id: String, val title: String, val author: String, val added: Long, val stickers: List<Sticker>)

/**
 * The stickers on this phone: the ones you made, the packs you added, and copies of the WhatsApp stickers you used lately.
 * They stay out of Android's own backup, which has room for 25 MB. A Yboard backup has the ones you made.
 */
object StickerStore {
    private const val MINE = "mine/"
    private const val PACKS = "packs/"
    private const val WHATSAPP = "whatsapp/"
    private const val PICTURE = ".webp"
    private const val TEXT = ".txt"
    private const val DAY = 86_400_000L
    private val ownFile = Regex("\\d{13}-[0-9a-f]{8}\\.(webp|txt)")

    private fun folder(context: Context, name: String) = File(context.filesDir, "stickers/$name")
    fun file(context: Context, sticker: Sticker) = folder(context, sticker.path)

    /** The picture, or null when it is gone. */
    fun read(context: Context, sticker: Sticker): ByteArray? = try {
        sticker.source?.let { source -> context.contentResolver.openInputStream(source)?.use { it.readBytes() } }
            ?: file(context, sticker).readBytes()
    } catch (_: Exception) {
        null
    }

    /** The file a chat can take [sticker] from, or null when it is gone. */
    fun ready(context: Context, sticker: Sticker): File? {
        val file = file(context, sticker)
        if (sticker.source != null && !file.isFile) read(context, sticker)?.let { write(file, it) }
        return file.takeIf { it.isFile }
    }

    /** Under its own name only when it is complete, so nothing ever finds half a picture. */
    private fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val draft = File(file.path + ".new")
        try {
            draft.writeBytes(bytes)
            if (!draft.renameTo(file)) throw IOException()
        } catch (error: IOException) {
            draft.delete()
            throw IllegalStateException("Couldn't save the sticker. Check your phone's free storage.", error)
        }
    }

    // ------------------------------------------------------------ made by you

    /** Named after the moment you made it, with what you made it from in a file next to it. */
    private fun ownName(time: Long) = "$time-${UUID.randomUUID().toString().take(8)}"

    /** Up to 1.39.0 nothing was kept, but the stickers you sent in the last days are still in the cache. */
    @Synchronized
    private fun mineFolder(context: Context): File {
        val folder = folder(context, MINE)
        if (folder.isDirectory) return folder
        val draft = folder(context, "mine.new").apply { deleteRecursively(); mkdirs() }
        val sent = File(context.cacheDir, "stickers").listFiles { file -> file.name.endsWith(PICTURE) }.orEmpty()
        sent.forEach { it.copyTo(File(draft, ownName(it.lastModified()) + PICTURE)) }
        if (draft.renameTo(folder)) sent.filter { it.lastModified() < System.currentTimeMillis() - DAY }.forEach { it.delete() }
        return folder
    }

    /** Newest first. */
    fun mine(context: Context): List<Sticker> {
        val folder = mineFolder(context)
        return folder.list().orEmpty().filter { it.endsWith(PICTURE) }.sortedDescending().map { name ->
            val text = File(folder, name.removeSuffix(PICTURE) + TEXT)
            Sticker(MINE + name, text = if (text.isFile) text.readText() else "")
        }
    }

    fun keep(context: Context, picture: ByteArray, text: String): Sticker {
        val name = ownName(System.currentTimeMillis())
        val folder = mineFolder(context)
        write(File(folder, name + TEXT), text.toByteArray())
        write(File(folder, name + PICTURE), picture)
        return Sticker(MINE + name + PICTURE, text)
    }

    private fun delete(context: Context, sticker: Sticker) {
        val file = file(context, sticker)
        file.delete()
        File(file.path.removeSuffix(PICTURE) + TEXT).delete()
    }

    /** The files of the stickers you made, for a backup. */
    fun export(context: Context): Map<String, ByteArray> = mineFolder(context).listFiles().orEmpty()
        .filter { ownFile.matches(it.name) }.sortedBy { it.name }.associate { it.name to it.readBytes() }

    /** Adds what is missing. Stickers you made since the backup stay. */
    fun restore(context: Context, files: Map<String, ByteArray>) {
        val folder = mineFolder(context)
        files.toSortedMap().forEach { (name, bytes) -> // texts come before their pictures
            val file = File(folder, name)
            if (ownFile.matches(name) && !file.exists()) write(file, bytes)
        }
    }

    // ----------------------------------------------------------------- packs

    /** The one you added last comes first. */
    fun packs(context: Context): List<StickerPack> = folder(context, PACKS).listFiles().orEmpty().mapNotNull { folder ->
        try {
            val content = JSONObject(File(folder, "pack.json").readText())
            val emoji = content.getJSONArray("emoji")
            StickerPack(folder.name, content.getString("title"), content.getString("author"), content.getLong("added"),
                List(emoji.length()) { Sticker("$PACKS${folder.name}/$it$PICTURE", emoji = emoji.getString(it)) })
        } catch (_: Exception) {
            null
        }
    }.sortedByDescending { it.added }

    /** [stickers]: each picture with the emoji it stands for. */
    fun addPack(context: Context, id: String, title: String, author: String, stickers: List<Pair<ByteArray, String>>) {
        val draft = File(context.cacheDir, "sticker_pack_$id").apply { deleteRecursively(); mkdirs() }
        stickers.forEachIndexed { i, (picture, _) -> File(draft, "$i$PICTURE").writeBytes(picture) }
        File(draft, "pack.json").writeText(JSONObject().put("title", title).put("author", author)
            .put("added", System.currentTimeMillis()).put("emoji", JSONArray(stickers.map { it.second })).toString())
        val folder = folder(context, PACKS + id)
        folder.deleteRecursively()
        folder.parentFile?.mkdirs()
        check(draft.renameTo(folder)) { "Couldn't save the pack." }
    }

    private fun removePack(context: Context, sticker: Sticker) { file(context, sticker).parentFile?.deleteRecursively() }

    // -------------------------------------------------------------- WhatsApp

    fun fromWhatsApp(name: String, source: Uri) = Sticker(WHATSAPP + name, source = source)

    /** The file stays WhatsApp's; Yboard just doesn't show it any more. */
    private fun hide(context: Context, sticker: Sticker) {
        Prefs.hideSticker(sticker.path.removePrefix(WHATSAPP))
        file(context, sticker).delete()
    }

    // ---------------------------------------------------------- one you hold

    /** What holding a sticker offers. */
    enum class Removal { DELETE, REMOVE_PACK, HIDE }

    fun removalOf(sticker: Sticker) = when {
        sticker.path.startsWith(MINE) -> Removal.DELETE
        sticker.path.startsWith(PACKS) -> Removal.REMOVE_PACK
        else -> Removal.HIDE
    }

    fun remove(context: Context, sticker: Sticker) = when (removalOf(sticker)) {
        Removal.DELETE -> delete(context, sticker)
        Removal.REMOVE_PACK -> removePack(context, sticker)
        Removal.HIDE -> hide(context, sticker)
    }

    // ---------------------------------------------------------------- recent

    /** What you sent lately and is still on the phone. */
    fun recent(context: Context): List<Sticker> = Prefs.recentStickers().map { Sticker(it) }.filter { file(context, it).isFile }

    /** Remembers [sticker] as sent, and forgets copies of WhatsApp stickers you haven't sent for a while. */
    fun sent(context: Context, sticker: Sticker) {
        Prefs.addRecentSticker(sticker.path)
        val recent = Prefs.recentStickers().toSet()
        folder(context, WHATSAPP).listFiles().orEmpty()
            .filter { WHATSAPP + it.name !in recent && it.lastModified() < System.currentTimeMillis() - DAY }.forEach { it.delete() }
    }
}
