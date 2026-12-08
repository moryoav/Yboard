package com.yboard.keyboard.local

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.MainThread
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal object TrainingSync {
    const val STORE_NAME = "training-drafts.sqlite3"
    const val MAX_DRAFT_CHARS = 4096
    val apps = setOf("com.whatsapp", "com.openai.chatgpt")
    private const val AUTO_MODEL = "automatic_model"
    private const val CAPTURE = "draft_sync"
    private const val INBOX = "https://yboard-model.yoavmor.com/draft-sync/v1/"
    private const val MAX_QUEUED = 4096

    data class State(
        val capture: Boolean = false,
        val modelUpdates: Boolean = false,
        val pending: Int = 0,
        val status: String? = null,
    ) {
        val active get() = capture || modelUpdates
    }

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private lateinit var prefs: SharedPreferences
    private lateinit var context: Context
    private lateinit var store: TrainingDraftStore
    private val writer = Executors.newSingleThreadExecutor()

    @MainThread fun init(context: Context) {
        if (::prefs.isInitialized) return
        this.context = context.applicationContext
        prefs = this.context.getSharedPreferences("yboard_training_sync", Context.MODE_PRIVATE)
        store = TrainingDraftStore(this.context, STORE_NAME)
        mutable.value = State(prefs.getBoolean(CAPTURE, false), prefs.getBoolean(AUTO_MODEL, false))
        if (File(this.context.noBackupFilesDir, STORE_NAME).isFile) {
            writer.execute { runCatching { updateCount() } }
        }
        TrainingSyncJob.schedule(this.context)
    }

    @MainThread fun setCapture(enabled: Boolean) {
        prefs.edit().putBoolean(CAPTURE, enabled).apply()
        mutable.update { it.copy(capture = enabled, status = null) }
        TrainingSyncJob.schedule(context)
    }

    @MainThread fun setModelUpdates(enabled: Boolean) {
        prefs.edit().putBoolean(AUTO_MODEL, enabled).apply()
        mutable.update { it.copy(modelUpdates = enabled) }
        TrainingSyncJob.schedule(context)
    }

    fun enqueue(app: String, text: String) {
        if (!state.value.capture || app !in apps || text.length !in 1..MAX_DRAFT_CHARS) return
        writer.execute {
            if (!state.value.capture) return@execute
            runCatching {
                if (store.count() >= MAX_QUEUED) {
                    status("The draft queue is full. Connect to sync it.")
                    return@runCatching
                }
                store.append(app, text)
                updateCount()
            }.onFailure { status("A draft could not be saved.") }
        }
    }

    fun upload(client: OkHttpClient, accessToken: (Boolean) -> String, running: () -> Boolean) {
        if (!state.value.capture || !running()) return
        val batch = store.nextBatch() ?: return
        val body = batch.envelope.toRequestBody("application/octet-stream".toMediaType())
        repeat(2) { attempt ->
            if (!state.value.capture || !running()) return
            val request = Request.Builder().url(INBOX + batch.id)
                .header("Accept", "application/json")
                .header("Authorization", "Bearer ${accessToken(attempt > 0)}")
                .put(body).build()
            val code = client.newCall(request).execute().use { it.code }
            when (code) {
                200 -> {
                    store.acknowledge(batch)
                    updateCount()
                    status("Unraid imported your last batch.")
                    return
                }
                202 -> {
                    status("Waiting for Unraid to import your encrypted batch.")
                    return
                }
                401 -> if (attempt > 0) throw PersonalGemmaAccess.SignInProblem("Sign in again to sync drafts.")
                else -> throw IOException("Cloudflare declined the draft batch")
            }
        }
    }

    fun status(message: String) {
        mutable.update { it.copy(status = message) }
    }

    private fun updateCount() {
        val count = store.count()
        mutable.update { it.copy(pending = count) }
    }
}
