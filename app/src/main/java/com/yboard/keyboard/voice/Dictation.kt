package com.yboard.keyboard.voice

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** A recording and the text that came of it so far. */
internal data class Dictation(
    val id: Long,
    /** The text box it was made for, as it was then. */
    val draft: VoiceDraft = VoiceDraft("", 0, 0),
    val transcript: String? = null,
    /** The whole text of that box with the dictation in it, once it is ready. */
    val revised: String? = null,
    /** There was no connection, so Yboard tries again by itself. True until a try worked, also while one is under way. */
    val offline: Boolean = false,
    /** How often it already did. */
    val tries: Int = 0,
) {
    /** The dictated words on their own. Null when the dictation changed other text of its box too, such as "delete that". */
    val words: String?
        get() {
            // A comma can take the place of the space at the end of "Hi Dana ".
            val added = revised?.let { draft.added(it, draft.before.trimEnd()) }?.trim() ?: return null
            // "Hi Dana" goes on with ", see you at eight". In another box that doesn't start with a comma.
            val words = if (draft.before.isBlank()) added else added.trimStart { it in ",;:.!?" || it.isWhitespace() }
            return words.ifEmpty { null }
        }

    /** What this changes in a box with the text [now]. Null when the text has to be written for that box first. */
    fun editIn(now: VoiceDraft): VoiceDraft.Edit? {
        val revised = revised ?: return null
        if (now.text == draft.text) return draft.editFor(revised, draft)
        if (words == null && now.text.isEmpty()) return VoiceDraft.Edit(VoiceDraft.Change(0, 0, revised), revised.length, revised.length)
        val words = words ?: return draft.editFor(revised, now)
        val continued = draft.before.isNotBlank() && now.atSentenceStart
        val change = now.insertion(if (continued) words.replaceFirstChar { it.uppercaseChar() } else words)
        val cursor = change.start + change.insert.length
        return VoiceDraft.Edit(change, cursor, cursor)
    }

    fun toJson(): String = JSONObject()
        .put("text", draft.text).put("start", draft.start).put("end", draft.end)
        .put("transcript", transcript).put("revised", revised)
        .put("offline", offline).put("tries", tries)
        .toString()

    companion object {
        fun fromJson(id: Long, json: String): Dictation {
            val o = JSONObject(json)
            fun text(name: String) = if (o.has(name)) o.getString(name) else null
            return Dictation(
                id, VoiceDraft(o.getString("text"), o.getInt("start"), o.getInt("end")),
                text("transcript"), text("revised"), o.getBoolean("offline"), o.getInt("tries"),
            )
        }
    }
}

/**
 * Keeps each recording on the phone, outside of Android's backup, until its text is in a box or you throw it away.
 * [older] is the one recording that versions before 1.41 kept.
 */
internal class DictationStore(private val folder: File, older: File? = null) {
    private fun audio(id: Long) = File(folder, "$id.wav")
    private fun details(id: Long) = File(folder, "$id.json")

    init {
        folder.mkdirs()
        if (older?.isFile == true) older.renameTo(audio(older.lastModified()))
    }

    fun load(): List<Dictation> {
        val files = folder.listFiles().orEmpty()
        files.filter { it.extension == "tmp" }.forEach { it.delete() }
        return files.mapNotNull { it.nameWithoutExtension.toLongOrNull() }.distinct().mapNotNull { id ->
            val dictation = read(id) ?: Dictation(id)
            if (dictation.transcript != null || audio(id).isFile) dictation else { remove(id); null }
        }
    }

    private fun read(id: Long): Dictation? = try {
        details(id).takeIf { it.isFile }?.let { Dictation.fromJson(id, it.readText()) }
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** False when the phone has no room for it. */
    fun save(dictation: Dictation): Boolean = write(details(dictation.id), dictation.toJson().toByteArray())

    fun saveAudio(id: Long, wav: ByteArray): Boolean = write(audio(id), wav)

    fun readAudio(id: Long): ByteArray = audio(id).readBytes()

    fun removeAudio(id: Long) {
        audio(id).delete()
    }

    fun remove(id: Long) {
        audio(id).delete()
        details(id).delete()
    }

    /** The file is there completely or not at all, also when the phone turns off in the middle. */
    private fun write(file: File, content: ByteArray): Boolean {
        val temporary = File(folder, "${file.name}.tmp")
        return try {
            temporary.outputStream().use {
                it.write(content)
                it.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE)
            true
        } catch (_: IOException) {
            temporary.delete()
            false
        }
    }
}
