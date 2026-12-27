package com.yboard.keyboard.ui

import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.stickers.WhatsAppStickers

/** Shows nothing itself. It opens Android's screen for choosing WhatsApp's folder of stickers, which a keyboard can't do. */
class StickerFolderActivity : ComponentActivity() {
    private val chooser = registerForActivityResult(StartActivityForResult()) { result ->
        val folder = result.data?.data
        if (result.resultCode == RESULT_OK && folder != null) try {
            WhatsAppStickers.choose(this, folder)
        } catch (_: SecurityException) {
            Toast.makeText(this, "Android didn't allow this folder. Try again.", Toast.LENGTH_LONG).show()
        }
        done()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        if (savedInstanceState != null) return // The chooser is still open.
        try {
            chooser.launch(WhatsAppStickers.chooser())
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(this, "This phone has no screen for choosing folders.", Toast.LENGTH_LONG).show()
            done()
        }
    }

    private fun done() {
        finishedAt = SystemClock.elapsedRealtime()
        finish()
    }

    companion object {
        /** When the folder was chosen, or you went back. */
        var finishedAt = 0L
    }
}
