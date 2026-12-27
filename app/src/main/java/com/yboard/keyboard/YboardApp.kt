package com.yboard.keyboard

import android.app.Application
import com.yboard.keyboard.ime.TypingDiagnostics
import com.yboard.keyboard.local.PersonalGemmaCleanup
import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.update.UpdateCheckJob
import com.yboard.keyboard.update.UpdateDownload
import com.yboard.keyboard.update.UpdateNotifications
import com.yboard.keyboard.usage.UsageStore
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.DictationRetryJob
import com.yboard.keyboard.voice.DictationStore
import com.yboard.keyboard.voice.Dictations
import com.yboard.keyboard.voice.VoiceOptions
import com.yboard.keyboard.voice.VoiceServices
import java.io.File

class YboardApp : Application() {
    /** Checks put others in place of the microphone and OpenAI. */
    @Volatile internal var voiceServices = VoiceServices()

    internal val dictations by lazy {
        Dictations(
            DictationStore(File(noBackupFilesDir, "dictations"), older = File(noBackupFilesDir, "pending-dictation.wav")),
            services = { voiceServices },
            options = ::voiceOptions,
            onOffline = { DictationRetryJob.schedule(this) },
        )
    }

    private fun voiceOptions(): VoiceOptions? {
        val settings = Prefs.current
        return ApiKeyStore.get(this)?.let {
            VoiceOptions(it, settings.voiceLanguageList, settings.myWords, settings.myWordPairs, settings.aiModels[AiFeature.REVIEW])
        }
    }

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        TypingDiagnostics.init(this)
        UsageStore.init(this)
        com.yboard.keyboard.local.QwenModel.init(this)
        PersonalGemmaCleanup.run(this)
        UpdateNotifications.initialize(this)
        UpdateDownload.initialize(this)
        UpdateCheckJob.schedule(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_COMPLETE || level == TRIM_MEMORY_RUNNING_CRITICAL) com.yboard.keyboard.local.LocalQwen.release()
    }
}
