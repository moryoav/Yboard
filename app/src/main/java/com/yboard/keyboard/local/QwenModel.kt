package com.yboard.keyboard.local

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import com.yboard.keyboard.DownloadService
import com.yboard.keyboard.FileDownload
import com.yboard.keyboard.onMobileData
import com.yboard.keyboard.sha256
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/** The pinned Gemma download in app-private no-backup storage. */
object QwenModel {
    // Made by scripts/trim-gemma.py and published in a release of its own.
    private const val GEMMA_FILE = "gemma-3-270m-qat-Q4_0-en-he.gguf"
    private const val GEMMA_URL = "https://github.com/moryoav/Yboard/releases/download/gemma-3-270m-en-he/$GEMMA_FILE"
    private const val GEMMA_ACCEPTED = "gemma_terms_2026_04_01"
    const val GEMMA_TERMS_URL = "https://gemma.ai/resources/terms/"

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
    private var transfer: FileDownload? = null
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
        val model = Variant.GEMMA
        val download = FileDownload(GEMMA_URL, part(model), model.size, model.sha256)
        transfer = download
        publish(current.copy(downloading = true, error = null))
        DownloadService.start(context, Intent(context, ModelDownloadService::class.java))
        worker.execute {
            val next = try {
                download.run(context::onMobileData) { publish(State(downloading = true, bytes = it)) }
                activate(download.part)
                State(ready = true)
            } catch (error: Exception) {
                State(bytes = download.part.length().coerceAtMost(model.size), error = download.explain(error))
            }
            synchronized(this) {
                transfer = null
                publish(next)
            }
        }
    }

    @Synchronized fun pause() { transfer?.stop() }

    private fun activate(part: File) {
        val model = Variant.GEMMA
        Files.move(part.toPath(), file(model).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        marker(model).writeText(verification(model))
    }
    private fun verification(model: Variant) = "${model.sha256}:${model.size}:${file(model).lastModified()}"

    /** Instrumentation imports the exact release model without exporting phone data. */
    @Synchronized internal fun importVerified(source: File) {
        val model = Variant.GEMMA
        val current = state.value.gemma
        check(transfer == null && !current.ready && !current.removing) { "Model already available or transfer pending" }
        check(source.length() == model.size) { "Wrong model size" }
        check(source.sha256() == model.sha256) { "Wrong model checksum" }
        val part = part(model)
        source.copyTo(part, overwrite = true)
        activate(part)
        publish(State(ready = true))
    }
}
