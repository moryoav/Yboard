package com.yboard.keyboard.local

import android.content.Context
import android.content.SharedPreferences
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** An authenticated adapter download for the pinned Gemma base. */
internal object PersonalGemma {
    private const val SERVICE = "https://yboard.yoavmor.com/personal-model/v1/"
    private const val MAX_BYTES = 16 * 1024 * 1024L
    private const val MAX_MANIFEST = 4096L
    private const val ACCESS_KEY = "access_key"
    private const val INSTALLED = "installed"
    private const val ENABLED = "enabled"
    private val keyPattern = Regex("[A-Za-z0-9_-]{43}")
    private val hashPattern = Regex("[0-9a-f]{64}")
    private val ggufMagic = byteArrayOf(0x47, 0x47, 0x55, 0x46)

    data class Adapter(val sha256: String, val bytes: Long, val createdAt: Instant)

    data class State(
        val hasKey: Boolean = false,
        val signedIn: Boolean = false,
        val installed: Adapter? = null,
        val enabled: Boolean = false,
        val busy: Boolean = false,
        val signingIn: Boolean = false,
        val message: String? = null,
        val error: String? = null,
    )

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val http = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).callTimeout(90, TimeUnit.SECONDS).build()
    private lateinit var prefs: SharedPreferences
    private lateinit var directory: File
    private lateinit var access: PersonalGemmaAccess

    @MainThread fun init(context: Context) {
        if (::prefs.isInitialized) return
        directory = File(context.noBackupFilesDir, "personal-gemma").apply { mkdirs() }
        prefs = context.getSharedPreferences("yboard_personal_model", Context.MODE_PRIVATE)
        access = PersonalGemmaAccess(prefs)
        val installed = runCatching {
            val json = JSONObject(prefs.getString(INSTALLED, null) ?: return@runCatching null)
            decodeManifest(json).takeIf {
                val file = file(it)
                file.length() == it.bytes && file.lastModified() == json.getLong("modified")
            }
        }.getOrNull()
        mutable.value = State(
            hasKey = prefs.getString(ACCESS_KEY, null)?.let(keyPattern::matches) == true,
            signedIn = access.signedIn,
            installed = installed,
            enabled = installed != null && prefs.getBoolean(ENABLED, false),
        )
    }

    fun activeDigest(model: QwenModel.Variant): String? =
        state.value.takeIf { model == QwenModel.Variant.GEMMA && it.enabled }?.installed?.sha256

    fun activeFile(model: QwenModel.Variant): File? = activeDigest(model)?.let { File(directory, "$it.gguf") }

    @MainThread fun setKey(text: String): Boolean {
        val key = text.trim()
        if (state.value.busy || !keyPattern.matches(key)) return false
        prefs.edit().putString(ACCESS_KEY, key).apply()
        mutable.update { it.copy(hasKey = true, message = null, error = null) }
        return true
    }

    @MainThread fun signIn(openBrowser: (Uri) -> Boolean) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, signingIn = true, message = null, error = null) }
        worker.execute {
            val result = runCatching { access.prepare(http) }
            main.post {
                val opened = result.getOrNull()?.let(openBrowser) == true
                mutable.update {
                    it.copy(
                        busy = false, signingIn = false,
                        message = if (opened) "Finish signing in from your browser." else null,
                        error = when {
                            opened -> null
                            result.isSuccess -> "Open a web browser on this device to sign in."
                            else -> signInError(result.exceptionOrNull())
                        },
                    )
                }
            }
        }
    }

    @MainThread fun finishSignIn(link: Uri) {
        if (state.value.busy) return
        mutable.update { it.copy(busy = true, signingIn = true, message = null, error = null) }
        worker.execute {
            val result = runCatching { access.finish(http, link) }
            main.post {
                mutable.update {
                    it.copy(signedIn = access.signedIn, busy = false, signingIn = false,
                        error = result.exceptionOrNull()?.let(::signInError))
                }
                if (result.isSuccess) download()
            }
        }
    }

    @MainThread fun signOut() {
        if (state.value.busy) return
        val result = runCatching { access.clear() }
        mutable.update {
            it.copy(signedIn = access.signedIn, message = null,
                error = if (result.isFailure) "Could not clear Cloudflare sign-in. Try again." else null)
        }
    }

    private fun signInError(failure: Throwable?): String =
        (failure as? PersonalGemmaAccess.SignInProblem)?.message ?: "Could not sign in to Cloudflare. Try again."

    @MainThread fun setEnabled(enabled: Boolean) {
        val base = QwenModel.Variant.GEMMA
        if (enabled && (state.value.installed == null || !QwenModel.state.value[base].ready || QwenModel.requiresTerms(base))) return
        if (!enabled && !state.value.enabled) return
        prefs.edit().putBoolean(ENABLED, enabled).apply()
        mutable.update { it.copy(enabled = enabled) }
        when {
            enabled && QwenModel.selected != base -> QwenModel.select(base)
            QwenModel.selected == base -> QwenModel.reloadSelected()
        }
    }

    @MainThread fun download(client: OkHttpClient = http) {
        if (state.value.busy) return
        val signedIn = access.signedIn
        val key = prefs.getString(ACCESS_KEY, null)
        if (!signedIn && key == null) return
        val previous = state.value.installed
        mutable.update { it.copy(busy = true, message = null, error = null) }
        worker.execute {
            val result = runCatching {
                if (signedIn) receiveSignedIn(client, previous) else receive(client, SERVICE, checkNotNull(key), previous)
            }
            main.post {
                result.onSuccess { adapter ->
                    applyDownload(previous, adapter, report = true)
                }.onFailure { failure ->
                    val message = when (failure) {
                        is DownloadProblem, is PersonalGemmaAccess.SignInProblem -> failure.message
                        else -> "Could not download Personal Gemma. Try again."
                    }
                    mutable.update { it.copy(signedIn = access.signedIn, busy = false, error = message) }
                }
            }
        }
    }

    fun scheduledClient(network: Network?): OkHttpClient = http.newBuilder().dispatcher(Dispatcher()).apply {
        if (network != null) {
            socketFactory(network.socketFactory)
            dns(object : Dns {
                override fun lookup(hostname: String) = network.getAllByName(hostname).toList()
            })
        }
    }.build()

    @MainThread fun runScheduledSync(
        task: TrainingSyncJob.Task,
        client: OkHttpClient,
        running: () -> Boolean,
        completed: (Boolean) -> Unit,
    ): Boolean {
        if (!access.signedIn) {
            TrainingSync.status("Sign in with email to resume sync.")
            return false
        }
        if (state.value.busy) {
            // Another job or a manual action is using the shared sign-in and model files.
            main.post { completed(true) }
            return true
        }
        val previous = state.value.installed
        val taskRunning = { running() && task.enabled(TrainingSync.state.value) }
        val uploadingDrafts = task == TrainingSyncJob.Task.UPLOAD_DRAFTS
        if (uploadingDrafts) TrainingSync.setUploading(true)
        mutable.update { it.copy(busy = true, error = null) }
        worker.execute {
            val upload = if (uploadingDrafts && taskRunning()) {
                runCatching { TrainingSync.upload(client, { refresh -> access.accessToken(client, refresh) }, taskRunning) }
            } else null
            val update = if (task == TrainingSyncJob.Task.UPDATE_MODEL && taskRunning()) {
                runCatching { receiveSignedIn(client, previous) }
            } else null
            main.post {
                if (uploadingDrafts) TrainingSync.setUploading(false)
                if (update?.isSuccess == true) {
                    applyDownload(previous, update.getOrNull(), report = false)
                } else {
                    mutable.update { it.copy(signedIn = access.signedIn, busy = false) }
                }
                val failed = upload?.isFailure == true || update?.isFailure == true
                if (taskRunning() && failed) {
                    TrainingSync.status(if (access.signedIn) {
                        if (uploadingDrafts) "Draft sync will retry." else "Personal model check will retry."
                    } else "Sign in with email to resume sync.")
                }
                completed(taskRunning() && access.signedIn && (failed || upload?.getOrNull() == true))
            }
        }
        return true
    }

    @MainThread private fun applyDownload(previous: Adapter?, adapter: Adapter?, report: Boolean) {
        mutable.update {
            it.copy(
                installed = adapter ?: previous, signedIn = access.signedIn, busy = false,
                message = when {
                    !report -> null
                    adapter == null -> "No personal model has been published yet."
                    adapter == previous -> "You have the latest personal model."
                    else -> "Personal model downloaded."
                },
            )
        }
        if (adapter != null && adapter != previous && activeDigest(QwenModel.selected) != null) {
            QwenModel.reloadSelected()
        }
    }

    private class DownloadProblem(message: String) : Exception(message)
    private class AccessRejected : Exception()

    private fun request(client: OkHttpClient, service: String, key: String, name: String) = client.newCall(
        Request.Builder().url(service + name).header("Authorization", "Bearer $key")
            .header("Accept", if (name.endsWith(".gguf")) "application/octet-stream" else "application/json").build()
    )

    private fun receiveSignedIn(client: OkHttpClient, previous: Adapter?): Adapter? {
        val service = PersonalGemmaAccess.MODEL_URL
        try {
            return receive(client, service, access.accessToken(client), previous)
        } catch (_: AccessRejected) {
            try {
                return receive(client, service, access.accessToken(client, refresh = true), previous)
            } catch (_: AccessRejected) {
                throw access.signInRequired()
            }
        }
    }

    private fun receive(client: OkHttpClient, service: String, key: String, previous: Adapter?): Adapter? {
        val manifest = request(client, service, key, "manifest.json").execute().use { response ->
            if (response.code == 404) return null
            if (response.code == 401 && service == PersonalGemmaAccess.MODEL_URL) throw AccessRejected()
            if (response.code == 401) throw DownloadProblem("The download key was rejected. Check the key and try again.")
            if (!response.isSuccessful) throw DownloadProblem("The personal model service is temporarily unavailable.")
            val source = response.body?.source() ?: throw DownloadProblem("The model information was empty.")
            if (source.request(MAX_MANIFEST + 1)) throw DownloadProblem("The model information is too large.")
            JSONObject(source.readUtf8())
        }
        val adapter = decodeManifest(manifest)
        if (adapter.sha256 == previous?.sha256 && file(adapter).isFile) return previous

        val part = File(directory, "download.part")
        try {
            request(client, service, key, "${adapter.sha256}.gguf").execute().use { response ->
                if (response.code == 401 && service == PersonalGemmaAccess.MODEL_URL) throw AccessRejected()
                if (response.code == 404) throw DownloadProblem("The personal model just changed. Check for updates again.")
                if (!response.isSuccessful) throw DownloadProblem("The model download failed. Try again.")
                val body = response.body ?: throw DownloadProblem("The model download was empty.")
                if (body.contentLength() >= 0 && body.contentLength() != adapter.bytes) {
                    throw DownloadProblem("The download did not match the expected size.")
                }
                val digest = MessageDigest.getInstance("SHA-256")
                var size = 0L
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            size += count
                            if (size > adapter.bytes) throw DownloadProblem("The download did not match the expected size.")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                        output.fd.sync()
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                if (size != adapter.bytes || hash != adapter.sha256 ||
                    !part.inputStream().use { input -> ggufMagic.all { input.read() == it.toInt() } }
                ) throw DownloadProblem("The personal model failed download verification.")
            }
            val target = file(adapter)
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            manifest.put("modified", target.lastModified())
            check(prefs.edit().putString(INSTALLED, manifest.toString()).commit())
            // Keep the prior file available to any inference already opening it.
            directory.listFiles()?.filter { it.extension == "gguf" && it != target && it.nameWithoutExtension != previous?.sha256 }
                ?.forEach { it.delete() }
            return adapter
        } finally {
            part.delete()
        }
    }

    private fun file(adapter: Adapter) = File(directory, "${adapter.sha256}.gguf")

    private fun decodeManifest(value: JSONObject): Adapter {
        val hash = value.optString("sha256")
        val bytes = value.optLong("bytes")
        if (value.optInt("schemaVersion") != 1 || value.optString("baseSha256") != QwenModel.Variant.GEMMA.sha256 ||
            !hashPattern.matches(hash) || bytes !in 256L..MAX_BYTES
        ) throw DownloadProblem("This personal model is for a different version of Gemma.")
        return Adapter(hash, bytes, Instant.parse(value.getString("createdAt")))
    }
}
