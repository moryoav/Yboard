package com.yboard.keyboard.backup

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import com.yboard.keyboard.settings.KeyboardTheme
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.text.FingerMap
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.ui.cleanupImages
import com.yboard.keyboard.voice.ApiKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Takes a backup of this phone and puts one back. Call it on the main thread, where the keyboard uses the same data. */
internal object PhoneBackup {
    /** Encrypts a backup into the cache, so nothing has to remember the password while you choose where to save it. */
    suspend fun prepare(context: Context, password: String) {
        val current = Prefs.current
        val recentEmoji = Prefs.recentEmoji()
        val (words, nextWords) = UserWords.export(context)
        val fingerMaps = FingerMap.export(context)
        withContext(Dispatchers.IO) {
            val photos = HashMap<String, ByteArray>()
            val settings = current.withPhotos { path ->
                val photo = File(path)
                photo.name.takeIf { photo.isFile }?.also { photos[it] = photo.readBytes() }
            }
            val backup = Backup(settings, photos, recentEmoji, ApiKeyStore.get(context), words, nextWords, fingerMaps, Build.MODEL,
                StickerStore.export(context))
            prepared(context).writeBytes(BackupFile.lock(backup, password).bytes)
        }
    }

    /** Moves the prepared backup to [place], and tells whether that worked. Leaves no half-written file behind. */
    suspend fun save(context: Context, place: Uri): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        val files = context.contentResolver
        var changed = false
        try {
            val bytes = prepared(context).readBytes()
            val output = files.openOutputStream(place, "wt") ?: throw IOException("No access to the file")
            changed = true
            output.use { it.write(bytes) }
            true
        } catch (_: Exception) {
            // Until something was written, this can still be an older backup that you wanted to replace.
            runCatching {
                if (changed || files.openFileDescriptor(place, "r")?.use { it.statSize } == 0L)
                    DocumentsContract.deleteDocument(files, place)
            }
            false
        } finally {
            discard(context)
        }
    }

    fun discard(context: Context) { prepared(context).delete() }

    /** Reads the file you picked, which can also come from the cloud. */
    suspend fun read(context: Context, place: Uri): BackupFile = withContext(Dispatchers.IO) {
        try {
            val input = context.contentResolver.openInputStream(place) ?: throw IOException("No access to the file")
            input.use(BackupFile::read)
        } catch (error: Exception) {
            throw error as? UnusableBackup ?: UnusableBackup("Yboard couldn't open this file.")
        }
    }

    /** Replaces what is on the phone, but stickers are only added. Starts with everything that can fail, so a failure changes no settings or words. */
    suspend fun restore(context: Context, backup: Backup) = withContext(NonCancellable) {
        try {
            val settings = withContext(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val paths = backup.photos.entries.withIndex().associate { (i, photo) ->
                    photo.key to File(context.filesDir, "bg_${now}_$i.jpg").apply { writeBytes(photo.value) }.absolutePath
                }
                StickerStore.restore(context, backup.stickers)
                backup.openAiKey?.let { ApiKeyStore.set(context, it) }
                backup.settings.withPhotos(paths::get)
            }
            UserWords.restore(context, backup.words, backup.nextWords)
            if (backup.phone == Build.MODEL) FingerMap.restore(context, backup.fingerMaps)
            Prefs.saveRecentEmoji(backup.recentEmoji)
            Prefs.update { settings }
        } finally {
            withContext(Dispatchers.IO) { cleanupImages(context, Prefs.current) }
        }
    }

    private fun prepared(context: Context) = File(context.cacheDir, "backup.yboard")

    private fun YboardSettings.withPhotos(change: (String) -> String?): YboardSettings {
        fun KeyboardTheme.changed() = copy(bgImagePath = bgImagePath?.let(change))
        return copy(theme = theme.changed(), savedThemes = savedThemes.map { it.changed() })
    }
}
