package com.yboard.keyboard.local

import android.content.Intent
import com.yboard.keyboard.DownloadService
import com.yboard.keyboard.ui.MainActivity

/** Keeps the Gemma download running after you close the app or the screen turns off. */
class ModelDownloadService : DownloadService(progressId = 2, endId = 3) {
    private val gemma get() = QwenModel.state.value.gemma

    override val title = "Downloading Gemma"
    override val state = QwenModel.state
    override fun percent() = gemma.run { percent.takeIf { downloading } }
    override fun end() = gemma.error?.takeUnless { MainActivity.visible }
        ?.let { notice("Gemma isn't downloaded yet", it, MainActivity.OPEN_GEMMA) }
    override fun resume(intent: Intent) = QwenModel.download(this)
    override fun stop() = QwenModel.pause()
}
