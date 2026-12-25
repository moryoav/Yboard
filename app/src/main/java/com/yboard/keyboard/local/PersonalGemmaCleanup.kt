package com.yboard.keyboard.local

import android.app.job.JobScheduler
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.security.KeyStore
import kotlin.concurrent.thread

/** Deletes what Personal Gemma stored in versions 1.23 to 1.27: queued drafts, sign-in, model and daily jobs. */
internal object PersonalGemmaCleanup {
    fun run(context: Context): Thread? {
        // Those versions always created this folder. It goes last, so an interrupted cleanup starts over.
        val folder = File(context.noBackupFilesDir, "personal-gemma")
        if (!folder.exists()) return null
        return thread(name = "YboardCleanup") {
            SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir, "training-drafts.sqlite3"))
            val scheduler = context.getSystemService(JobScheduler::class.java)
            for (id in 482..484) scheduler.cancel(id)
            context.deleteSharedPreferences("yboard_personal_model")
            context.deleteSharedPreferences("yboard_training_sync")
            runCatching {
                KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry("yboard_personal_gemma_access")
            }
            folder.deleteRecursively()
        }
    }
}
