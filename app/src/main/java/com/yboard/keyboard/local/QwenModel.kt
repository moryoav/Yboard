package com.yboard.keyboard.local

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.os.SystemClock
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The pinned Gemma download in app-private no-backup storage. */
object QwenModel {
    // Made by scripts/trim-gemma.py and published in a release of its own.
    private const val GEMMA_FILE = "gemma-3-270m-qat-Q4_0-en-he.gguf"
    private const val GEMMA_URL = "https://github.com/moryoav/Yboard/releases/download/gemma-3-270m-en-he/$GEMMA_FILE"
    private const val GEMMA_ACCEPTED = "gemma_terms_2026_04_01"
    const val GEMMA_TERMS_URL = "https://gemma.ai/resources/terms/"
    private const val NO_SPACE = "Not enough free space. Free some storage and try again."
    private const val RETRY_SECONDS = 3L
    private const val PATIENCE_MS = 60_000L

    enum class Variant(
        val label: String,
        val fileName: String,
        val size: Long,
        val sha256: String,
        internal val marker: String,
    ) {
        GEMMA("Gemma 3 270M for English and Hebrew", GEMMA_FILE, 122_794_432L,
            "335076a0a6e6e590f73f12f1db287078b4fec21fbfcf13dcda96b86cb017f813", "verified-gemma270m-en-he"),

        // Retired. These can no longer be downloaded, but a phone may still have one from an earlier version.
        GEMMA_FULL("Gemma 3 270M Base", "gemma-3-270m-qat-Q4_0.gguf", 241_409_024L,
            "0c4a546e737759fd7c60f4c34704f12cc3273222ba44a5bc3d6ba9d6053a9f9f", "verified-gemma270m"),
        QWEN3("Qwen3-0.6B-Base", "Qwen3-0.6B-Base-Q4_K_M.gguf", 396_704_544L,
            "ea719cfda3898e7eaf3fcebef8250857b9c7e3152b54632cf0293fdc6069cd58", "verified"),
        QWEN35("Qwen3.5-0.8B-Base", "Qwen3.5-0.8B-Base-Q4_K_M.gguf", 547_308_064L,
            "250053ed8e33a8ddc4e4516cbfe06b51f2cc6c77da298c1c9a1e72c6df012123", "verified-qwen35");

        val megabytes get() = "${(size + 500_000) / 1_000_000}\u00a0MB" // never split over two lines
    }

    data class State(
        val ready: Boolean = false,
        val downloading: Boolean = false,
        val removing: Boolean = false,
        val bytes: Long = 0,
        val error: String? = null,
    ) {
        /** How much of Gemma has arrived. */
        val percent: Int get() = (bytes * 100 / Variant.GEMMA.size).toInt()
    }

    /** Gemma's download, and the [retired] model that keeps predictions working until Gemma is ready. */
    data class Catalog(val gemma: State = State(), val retired: Variant? = null) {
        /** Of the models that an earlier version [left] on the phone, Gemma stays in use, or else the one you had [chosen]. */
        constructor(left: List<Variant>, chosen: String?) :
            this(retired = left.find { it == Variant.GEMMA_FULL } ?: left.find { it.name == chosen } ?: left.firstOrNull())

        val selected: Variant get() = retired ?: Variant.GEMMA

        /** What the setup shows. For it, the Gemma of an earlier version will do. */
        val setup: State get() = if (retired == Variant.GEMMA_FULL) State(ready = true) else gemma
        operator fun get(model: Variant): State = if (model == Variant.GEMMA) gemma else State(ready = model == retired)
        fun withGemma(next: State) = Catalog(next, retired.takeUnless { next.ready })
    }
    private val mutable = MutableStateFlow(Catalog())
    val state = mutable.asStateFlow()
    val selected get() = state.value.selected
    val selectedState get() = state.value.let { it[it.selected] }
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val http = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build()
    private class Transfer {
        @Volatile var call: Call? = null
        private val stop = CountDownLatch(1)
        val stopped get() = stop.count == 0L
        fun stop() { stop.countDown(); call?.cancel() }
        /** Returns true as soon as the transfer is stopped. */
        fun wait(seconds: Long) = stop.await(seconds, TimeUnit.SECONDS)
    }
    private var transfer: Transfer? = null
    private var prefs: SharedPreferences? = null
    private var directory: File? = null

    @Synchronized fun init(context: Context) {
        if (directory != null) return
        // The folder keeps its original name so existing Gemma downloads are found.
        directory = File(context.applicationContext.noBackupFilesDir, "qwen").apply { mkdirs() }
        prefs = context.applicationContext.getSharedPreferences("yboard_local_model", Context.MODE_PRIVATE)
        val left = Variant.entries.filter { it != Variant.GEMMA && readState(it).ready }
        // Earlier versions saved the chosen model under this key.
        mutable.value = Catalog(left, prefs?.getString("selected", null)).withGemma(readState(Variant.GEMMA))
        worker.execute(::deleteRetired)
    }

    fun file(model: Variant): File = File(checkNotNull(directory) { "Model store is not initialized" }, model.fileName)
    private fun part(model: Variant) = File(directory, "${model.fileName}.part")
    private fun marker(model: Variant) = File(directory, model.marker)
    private fun files(model: Variant) = listOf(part(model), file(model), marker(model))

    private fun readState(model: Variant): State {
        val ready = file(model).length() == model.size && runCatching {
            marker(model).readText() == verification(model)
        }.getOrDefault(false)
        return State(ready = ready, bytes = part(model).length().coerceAtMost(model.size))
    }

    /** Frees the storage of every retired model that is not in use. */
    private fun deleteRetired() {
        Variant.entries.filter { it != Variant.GEMMA && it != selected }.flatMap(::files).forEach { it.delete() }
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    fun requiresTerms(): Boolean = prefs?.getBoolean(GEMMA_ACCEPTED, false) != true

    @MainThread fun acceptGemmaTerms() {
        checkNotNull(prefs).edit().putBoolean(GEMMA_ACCEPTED, true).apply()
    }

    private fun publish(next: State) {
        val previous = state.value
        mutable.update { it.withGemma(next) }
        if (previous.selected != selected) {
            // Gemma took over from a retired model.
            worker.execute(::deleteRetired)
            main.post { reloadSelected() }
        } else if (selected == Variant.GEMMA && (previous.gemma.ready != next.ready ||
                previous.gemma.downloading != next.downloading || previous.gemma.removing != next.removing)) {
            main.post { listeners.forEach { it() } }
        }
    }

    @MainThread internal fun reloadSelected() {
        LocalQwen.release()
        listeners.forEach { it() }
    }

    @MainThread @Synchronized fun remove() {
        if (!state.value.gemma.ready) return
        publish(State(removing = true))
        LocalQwen.release()
        worker.execute {
            val removal = runCatching { files(Variant.GEMMA).forEach { Files.deleteIfExists(it.toPath()) } }
            publish(readState(Variant.GEMMA).copy(error = if (removal.isFailure) "Could not remove the model. Try again." else null))
        }
    }

    @Synchronized fun download(context: Context) {
        init(context)
        val current = state.value.gemma
        if (transfer != null || current.ready || current.removing || requiresTerms()) return
        val job = Transfer()
        transfer = job
        publish(current.copy(downloading = true, error = null))
        ModelDownloadService.start(context)
        val network = context.getSystemService(ConnectivityManager::class.java)
        worker.execute {
            val part = part(Variant.GEMMA)
            val next = try {
                receivePatiently(job, part, network)
                State(ready = true)
            } catch (error: Exception) {
                State(bytes = part.length().coerceAtMost(Variant.GEMMA.size), error = if (job.stopped) null else explain(error))
            }
            synchronized(this) {
                transfer = null
                publish(next)
            }
        }
    }

    /** Goes on by itself after a short loss of connection, but moves from Wi-Fi to mobile data only when you say so. */
    private fun receivePatiently(job: Transfer, part: File, network: ConnectivityManager) {
        fun onMobileData() = network.activeNetwork != null && network.isActiveNetworkMetered
        val mobileData = onMobileData()
        var lastProgress: Long? = null
        while (true) {
            val before = part.length()
            try {
                return receive(job, part)
            } catch (error: IOException) {
                val now = SystemClock.elapsedRealtime()
                if (part.length() > before) lastProgress = now
                if (lastProgress == null || now - lastProgress > PATIENCE_MS || job.wait(RETRY_SECONDS)) throw error
                check(mobileData || !onMobileData()) { "Wi-Fi dropped out, so the download stopped. Resuming uses mobile data." }
            }
        }
    }

    /** What you can do about it, instead of the network library's own wording. */
    private fun explain(error: Exception): String = when {
        error !is IOException -> error.message ?: "Could not download the model. Try again."
        (error.cause as? ErrnoException)?.errno == OsConstants.ENOSPC -> NO_SPACE
        else -> "No connection to the download server. Check your internet and try again."
    }

    private fun receive(job: Transfer, part: File) {
        val model = Variant.GEMMA
        if (part.length() > model.size) check(part.delete())
        // A process can stop after receiving the final byte but before activation.
        if (part.length() == model.size) {
            if (checksum(part) == model.sha256) {
                activate(part)
                return
            }
            check(part.delete())
        }
        var offset = part.length()
        check(StatFs(checkNotNull(directory).absolutePath).availableBytes > model.size - offset + 32L * 1024 * 1024) {
            NO_SPACE
        }
        // An origin that ignores Range may send the entire file again.
        val request = Request.Builder().url(GEMMA_URL).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
        val requestCall = http.newCall(request)
        job.call = requestCall
        if (job.stopped) requestCall.cancel()
        requestCall.execute().use { response ->
            check(response.isSuccessful) { "The model could not be downloaded. Check the connection and try again." }
            if (offset > 0 && response.code != 206) offset = 0
            if (response.code == 206) check(response.header("Content-Range")?.startsWith("bytes $offset-") == true) { "The download could not be resumed. Try again." }
            val digest = MessageDigest.getInstance("SHA-256")
            if (offset > 0) part.inputStream().use { input ->
                val buffer = ByteArray(128 * 1024)
                while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
            }
            var count = offset
            var lastUpdate = 0L
            java.io.FileOutputStream(part, offset > 0).use { output ->
                response.body?.byteStream()?.use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        if (job.stopped) throw IOException("Download paused")
                        val size = input.read(buffer)
                        if (size < 0) break
                        count += size
                        check(count <= model.size) { "The model download did not match the expected file." }
                        digest.update(buffer, 0, size); output.write(buffer, 0, size)
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUpdate > 200) { publish(State(downloading = true, bytes = count)); lastUpdate = now }
                    }
                } ?: error("The model download was empty.")
                output.fd.sync()
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            check(count == model.size) { "The download was interrupted. Tap Resume download to continue." }
            if (hash != model.sha256) {
                part.delete()
                error("The download did not pass verification. Please download it again.")
            }
            activate(part)
        }
    }

    @Synchronized fun pause() { transfer?.stop() }

    private fun activate(part: File) {
        val model = Variant.GEMMA
        Files.move(part.toPath(), file(model).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        marker(model).writeText(verification(model))
    }
    private fun checksum(source: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        source.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private fun verification(model: Variant) = "${model.sha256}:${model.size}:${file(model).lastModified()}"

    /** Instrumentation imports the exact release model without exporting phone data. */
    @Synchronized internal fun importVerified(source: File) {
        val model = Variant.GEMMA
        val current = state.value.gemma
        check(transfer == null && !current.ready && !current.removing) { "Model already available or transfer pending" }
        check(source.length() == model.size) { "Wrong model size" }
        check(checksum(source) == model.sha256) { "Wrong model checksum" }
        val part = part(model)
        source.copyTo(part, overwrite = true)
        activate(part)
        publish(State(ready = true))
    }
}
