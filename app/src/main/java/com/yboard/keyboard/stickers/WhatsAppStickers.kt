package com.yboard.keyboard.stickers

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.yboard.keyboard.settings.Prefs

/**
 * The stickers people sent you on WhatsApp. It keeps them in a folder, which Yboard can read once you have chosen it
 * on Android's own screen. They stay where they are; only the ones you send are copied.
 */
object WhatsAppStickers {
    private const val APP = "com.whatsapp"
    private const val STORAGE = "com.android.externalstorage.documents"
    private const val FOLDER = "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers"

    /** WhatsApp's own icon, or null when it isn't on this phone. */
    fun icon(context: Context): Drawable? = try {
        context.packageManager.getApplicationIcon(APP)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Android's screen for choosing a folder. It starts in WhatsApp's. */
    fun chooser(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri(STORAGE, FOLDER))

    fun choose(context: Context, folder: Uri) {
        context.contentResolver.takePersistableUriPermission(folder, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        Prefs.whatsAppFolder = folder.toString()
    }

    /** The folder you chose, as long as Yboard may still read it. */
    private fun folder(context: Context): Uri? = Prefs.whatsAppFolder?.let(Uri::parse)?.takeIf { folder ->
        context.contentResolver.persistedUriPermissions.any { it.uri == folder && it.isReadPermission }
    }

    fun isChosen(context: Context) = folder(context) != null

    /** Newest first, without the ones you hid. Can take a second when there are thousands. */
    fun all(context: Context): List<Sticker> = try {
        folder(context)?.let { list(context, it) }.orEmpty()
    } catch (_: Exception) {
        emptyList() // The folder is gone, or Android doesn't let Yboard read it any more.
    }

    private fun list(context: Context, folder: Uri): List<Sticker> {
        val found = ArrayList<Pair<Long, Sticker>>()
        val files = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE)
        context.contentResolver.query(files, columns, null, null, null)?.use { file ->
            val hidden = Prefs.hiddenStickers().toSet() // only now: you can hide one while Android looks through the folder
            while (file.moveToNext()) {
                val name = file.getString(1)
                if (!name.endsWith(".webp", ignoreCase = true) || '/' in name || name in hidden) continue
                if (!file.isNull(3) && file.getLong(3) == 0L) continue // a download that failed
                val place = DocumentsContract.buildDocumentUriUsingTree(folder, file.getString(0))
                found.add(file.getLong(2) to StickerStore.fromWhatsApp(name, place))
            }
        }
        return found.sortedByDescending { it.first }.map { it.second }
    }
}
