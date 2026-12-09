package com.yboard.keyboard.local

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.yboard.keyboard.text.ScoredWord
import com.yboard.keyboard.text.PredictedPunctuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CancellationException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One resident model and a bounded latest-request queue. Never calls a cloud API. */
object LocalQwen {
    data class Status(
        val loaded: Boolean = false,
        val loading: Boolean = false,
        val error: String? = null,
        val model: QwenModel.Variant? = null,
    )
    data class Result(val candidates: List<ScoredWord>, val punctuation: List<ScoredWord>, val elapsedMs: Long) {
        val words: List<String> get() = candidates.map { it.word }
    }
    data class RankTiming(
        val workerWaitMs: Long, val modelLoadMs: Long, val contextMs: Long, val scoringMs: Long, val callbackWaitMs: Long,
    )
    private const val COMPLETION_LIMIT = 3
    private const val NEXT_WORD_LIMIT = 6
    private val mutable = MutableStateFlow(Status())
    val status = mutable.asStateFlow()
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, LinkedBlockingQueue(1),
        { task -> Thread(task, "YboardQwen") }, ThreadPoolExecutor.DiscardOldestPolicy())
    @Volatile private var ticket = 0L
    private data class Preparation(val context: String, val model: QwenModel.Variant)
    private var preparation: Preparation? = null // guarded by this object's monitor
    private var onRankCancelled: (() -> Unit)? = null
    private var handle = 0L // worker thread only
    private var loadedModel: QwenModel.Variant? = null // worker thread only
    private var loadedAdapter: String? = null // worker thread only
    @Volatile private var clearPending = false
    @Volatile private var releasePending = false

    fun init(context: Context) { QwenModel.init(context) }
    @Synchronized fun cancel(): Long {
        ticket = try { QwenNative.cancel() } catch (_: LinkageError) { ticket + 1 }
        worker.queue.clear()
        preparation = null
        onRankCancelled?.let { main.post { it() } }
        onRankCancelled = null
        return ticket
    }
    private fun ensureLoaded(model: QwenModel.Variant) {
        applyMaintenance()
        check(QwenModel.state.value[model].ready) { "Download the model under Yboard → AI models → Local predictions." }
        val adapter = PersonalGemma.activeFile(model)?.absolutePath
        if (loadedModel == model && loadedAdapter == adapter) return
        closeModel()
        mutable.value = Status(loading = true, model = model)
        val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4)
        handle = QwenNative.load(QwenModel.file(model).absolutePath, threads, adapter)
        check(handle != 0L) { "The model could not be loaded on this device." }
        loadedModel = model
        loadedAdapter = adapter
        mutable.value = Status(loaded = true, model = model)
    }
    fun warmUp(context: Context) {
        init(context)
        val catalog = QwenModel.state.value
        val model = catalog.selected
        val current = mutable.value
        if (!catalog[model].ready || current.model == model && (current.loaded || current.loading)) return
        worker.execute {
            if (model != QwenModel.selected) return@execute
            runCatching { ensureLoaded(model) }
                .onFailure { mutable.value = Status(error = it.message ?: "The model could not be loaded", model = model) }
        }
    }
    @Synchronized fun clearContext() {
        clearPending = true
        cancel()
        worker.execute { applyMaintenance() }
    }
    @Synchronized fun release() {
        releasePending = true
        cancel()
        worker.execute { applyMaintenance() }
    }
    private fun closeModel() {
        if (handle != 0L) QwenNative.close(handle)
        handle = 0L
        loadedModel = null
        loadedAdapter = null
    }
    private fun applyMaintenance() {
        synchronized(this) {
            if (releasePending) {
                closeModel()
                releasePending = false
                clearPending = false
                mutable.value = Status()
            } else if (clearPending) {
                if (handle != 0L) QwenNative.clear(handle)
                clearPending = false
            }
        }
    }

    @Synchronized fun prepare(context: String): Long {
        val model = QwenModel.selected
        val id = cancel()
        preparation = Preparation(context, model)
        worker.execute {
            if (id != ticket) return@execute
            runCatching { ensureLoaded(model); if (id == ticket) QwenNative.prepare(handle, context, id) }
                .onFailure { if (id == ticket) mutable.value = Status(loaded = loadedModel == model, error = it.message, model = model) }
        }
        return id
    }

    fun predict(context: String, prefix: String, callback: (kotlin.Result<Result>) -> Unit): Long {
        val model = QwenModel.selected
        val id = cancel()
        worker.execute {
            if (id != ticket) return@execute
            val result = runCatching {
                val start = SystemClock.elapsedRealtime()
                ensureLoaded(model)
                val scores = DoubleArray(if (prefix.isEmpty()) NEXT_WORD_LIMIT else COMPLETION_LIMIT)
                val markScores = if (prefix.isEmpty()) DoubleArray(PredictedPunctuation.marks.size) else null
                val words = QwenNative.predict(handle, context, prefix, id, scores, markScores)
                val candidates = words.mapIndexed { index, word -> ScoredWord(word, scores[index]) }
                val punctuation = markScores?.mapIndexed { index, score ->
                    ScoredWord(PredictedPunctuation.marks[index], score)
                }.orEmpty()
                Result(candidates, punctuation, SystemClock.elapsedRealtime() - start)
            }
            main.post {
                if (id == ticket) {
                    mutable.value = Status(loaded = mutable.value.loaded && mutable.value.model == model,
                        error = result.exceptionOrNull()?.message, model = model)
                    callback(result)
                }
            }
        }
        return id
    }

    @Synchronized fun rank(
        context: String,
        words: List<String>,
        preparedTicket: Long? = null,
        onTiming: ((RankTiming) -> Unit)? = null,
        callback: (kotlin.Result<DoubleArray>) -> Unit,
    ): Long {
        val model = QwenModel.selected
        // Keep an in-flight preparation for the same context alive on the serial model worker.
        val id = if (preparedTicket == ticket && preparation == Preparation(context, model)) ticket else cancel()
        preparation = null
        onRankCancelled = { callback(kotlin.Result.failure(CancellationException())) }
        val queued = if (onTiming != null) SystemClock.elapsedRealtime() else 0L
        worker.execute {
            if (id != ticket) return@execute
            val started = if (onTiming != null) SystemClock.elapsedRealtime() else 0L
            val nativeTimes = if (onTiming != null) LongArray(2) else null
            var loaded = started
            val result = runCatching {
                ensureLoaded(model)
                if (onTiming != null) loaded = SystemClock.elapsedRealtime()
                QwenNative.score(handle, context, words.toTypedArray(), id, nativeTimes)
            }
            val completed = if (onTiming != null) SystemClock.elapsedRealtime() else 0L
            main.post {
                synchronized(this) {
                    if (id != ticket) return@post
                    onRankCancelled = null
                }
                mutable.value = Status(loaded = mutable.value.loaded && mutable.value.model == model,
                    error = result.exceptionOrNull()?.message, model = model)
                if (onTiming != null && nativeTimes != null && result.isSuccess) {
                    onTiming(RankTiming(started - queued, loaded - started, nativeTimes[0], nativeTimes[1],
                        SystemClock.elapsedRealtime() - completed))
                }
                callback(result)
            }
        }
        return id
    }

    /** Diagnostics run on the instrumentation thread while the IME is not active. */
    internal fun predictBlocking(context: String, prefix: String = ""): Result {
        val done = java.util.concurrent.CountDownLatch(1)
        var answer: kotlin.Result<Result>? = null
        predict(context, prefix) { answer = it; done.countDown() }
        check(done.await(60, TimeUnit.SECONDS)) { "Qwen benchmark timed out" }
        return checkNotNull(answer).getOrThrow()
    }
}
