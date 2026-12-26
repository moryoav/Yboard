package com.yboard.keyboard

import android.app.Instrumentation
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import com.yboard.keyboard.local.LocalQwen
import com.yboard.keyboard.local.PersonalGemmaCleanup
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.settings.SecretCipher
import com.yboard.keyboard.update.UpdateCheckJob
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Real local inference using synthetic sentences only. No API key or cloud request. */
internal object QwenChecks {
    private val model = QwenModel.Variant.GEMMA

    /** Also covers the switch from a retired model that an earlier version left on the device. */
    fun download(instrumentation: Instrumentation): String {
        val context = instrumentation.targetContext
        QwenModel.init(context)
        fun gemma() = QwenModel.state.value.gemma
        if (gemma().ready) return "Verified ${model.label} already installed"
        val retired = QwenModel.state.value.retired
        fun await(label: String, condition: () -> Boolean) {
            val deadline = SystemClock.elapsedRealtime() + 120_000
            while (!condition() && SystemClock.elapsedRealtime() < deadline) {
                gemma().error?.let { error(it) }
                SystemClock.sleep(100)
            }
            check(condition()) { "Timed out: $label" }
        }
        instrumentation.runOnMainSync { QwenModel.acceptGemmaTerms() }
        QwenModel.download(context)
        await("download bytes") { gemma().let { it.bytes > 2_000_000 || it.ready } }
        if (!gemma().ready) {
            QwenModel.pause()
            await("pause") { !gemma().downloading }
            if (!gemma().ready) {
                check(gemma().bytes > 0)
                if (retired != null) {
                    check(QwenModel.selected == retired && LocalQwen.predictBlocking("I will be").words.isNotEmpty()) {
                        "${retired.label} stopped working before ${model.label} was ready"
                    }
                }
                QwenModel.download(context)
                await("verified resume") { gemma().ready }
            }
        }
        check(QwenModel.file(model).length() == model.size)
        if (retired != null) await("removal of ${retired.label}") { !QwenModel.file(retired).exists() }
        instrumentation.waitForIdleSync() // The keyboard cancels predictions when the model changes.
        check(QwenModel.selected == model && LocalQwen.predictBlocking("I will be").words.isNotEmpty())
        check(LocalQwen.status.value.model == model)
        return "${model.label} public model download, pause, resume, size and SHA-256 verification passed" +
            retired?.let { "; replaced ${it.label}" }.orEmpty()
    }

    /** Recreates what versions 1.23 to 1.27 stored, with synthetic content. */
    fun personalGemmaCleanup(instrumentation: Instrumentation): String {
        val context = instrumentation.targetContext
        val scheduler = context.getSystemService(JobScheduler::class.java)
        val drafts = File(context.noBackupFilesDir, "training-drafts.sqlite3")
        val folder = File(context.noBackupFilesDir, "personal-gemma").apply { mkdirs() }
        File(folder, "synthetic.gguf").writeText("synthetic")
        SQLiteDatabase.openOrCreateDatabase(drafts, null).use { it.execSQL("CREATE TABLE IF NOT EXISTS drafts(text TEXT)") }
        val settings = listOf("yboard_personal_model", "yboard_training_sync")
        settings.forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().putBoolean("synthetic", true).commit() }
        for (id in 482..484) scheduler.schedule(JobInfo.Builder(id, ComponentName(context, UpdateCheckJob::class.java))
            .setMinimumLatency(TimeUnit.DAYS.toMillis(1)).build())
        val others = scheduler.allPendingJobs.map { it.id } - (482..484)
        val store = File(context.noBackupFilesDir, "qwen").list().orEmpty().sorted()
        val signIn = SecretCipher("yboard_personal_gemma_access").encrypt("synthetic")
        val kept = SecretCipher("yboard_cleanup_check").encrypt("synthetic")
        checkNotNull(PersonalGemmaCleanup.run(context)).join(10_000)
        check(!folder.exists() && !drafts.exists()) { "Personal Gemma files remain" }
        settings.forEach { check(!File(context.dataDir, "shared_prefs/$it.xml").exists()) { "$it remains" } }
        check(scheduler.allPendingJobs.map { it.id }.sorted() == others.sorted()) { "Unexpected scheduled jobs" }
        check(File(context.noBackupFilesDir, "qwen").list().orEmpty().sorted() == store) { "The base model changed" }
        check(runCatching { SecretCipher("yboard_personal_gemma_access").decrypt(signIn) }.isFailure) { "The sign-in key remains" }
        check(SecretCipher("yboard_cleanup_check").decrypt(kept) == "synthetic") { "Another key was removed" }
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.run {
            deleteEntry("yboard_personal_gemma_access")
            deleteEntry("yboard_cleanup_check")
        }
        check(PersonalGemmaCleanup.run(context) == null)
        return "Personal Gemma drafts, model, sign-in, settings and jobs removed; base model, other keys and other jobs kept"
    }

    fun core(instrumentation: Instrumentation, importPath: String?): String {
        QwenModel.init(instrumentation.targetContext)
        if (importPath != null && !QwenModel.state.value.gemma.ready) QwenModel.importVerified(File(importPath))
        check(QwenModel.state.value.gemma.ready) { "Download or import ${model.label} first" }
        val report = JSONArray()
        val fixtures = listOf(
            "automation " to "", "" to "hel", "See you" to "tom", "I will let you" to "", "I will be there" to "s",
            "If you're free " to "", "Thanks for your help " to "", "אני בדרך" to "", "תודה רבה" to "",
        )
        for ((sentence, prefix) in fixtures) {
            val output = LocalQwen.predictBlocking(sentence, prefix)
            check(output.words.isNotEmpty()) { "${model.label} returned no options for a synthetic fixture" }
            val limit = if (prefix.isEmpty()) 6 else 3
            check(output.candidates.size <= limit && output.candidates.all { it.score.isFinite() && it.score < 0.0 })
            check(output.candidates.zipWithNext().all { (a, b) -> a.score >= b.score })
            check(output.words.all { it.startsWith(prefix, true) })
            if (prefix.isEmpty()) {
                check(output.punctuation.map { it.word } == listOf(",", "."))
                check(output.punctuation.all { it.score.isFinite() && it.score < 0.0 })
            } else {
                check(output.punctuation.isEmpty())
            }
            if (sentence == "automation ") {
                check(output.words.any { it == "is" || it == "and" }) { "A short message fragment produced filler instead of a continuation" }
            }
            report.put(JSONObject().put("sentence", sentence).put("prefix", prefix).put("words", JSONArray(output.words))
                .put("scores", JSONArray(output.candidates.map { it.score }))
                .put("punctuation", JSONObject(output.punctuation.associate { it.word to it.score }))
                .put("ms", output.elapsedMs))
        }
        val candidates = listOf("there", "three", "the")
        val values = rank("I will be", candidates)
        check(values[0] > values[1]) { "Sentence context did not prefer there over three" }
        val geometry = listOf(com.yboard.keyboard.text.SwipeDecoder.Candidate("there", 0f),
            com.yboard.keyboard.text.SwipeDecoder.Candidate("three", .47287515f), com.yboard.keyboard.text.SwipeDecoder.Candidate("the", .47822356f))
        check(com.yboard.keyboard.text.GlideRanking.rank(geometry, values).first() == "there") { "Language probability overwhelmed the gesture's clear detour" }
        report.put(JSONObject().put("rank", "I will be [there, three, the]").put("scores", JSONArray(values.toList())))
        checkPreparedRanking("I will be", candidates, values)
        for ((start, other) in listOf("please" to "lease", "good" to "food")) {
            val first = rank("", listOf(start, other))
            check(first[0] > first[1]) { "The first word of a message was read as $other instead of $start" }
        }

        val cancelled = CountDownLatch(1)
        var stale: Result<DoubleArray>? = null
        instrumentation.runOnMainSync {
            LocalQwen.rank("I will be", candidates) { stale = it; cancelled.countDown() }
            LocalQwen.release()
        }
        check(cancelled.await(10, TimeUnit.SECONDS))
        check(stale?.exceptionOrNull() is java.util.concurrent.CancellationException)
        check(rank("I will be", candidates).contentEquals(values)) { "Reloading the model changed its scores" }
        report.put(checkReadingGoesOn())
        val hebrew = rank("אני רוצה לשתות", listOf("מים", "שמים"))
        check(hebrew.all { it.isFinite() } && hebrew[0] > hebrew[1]) { "Hebrew sentence did not prefer water" }
        return JSONObject().put("model", model.label).put("checks", report).toString()
    }

    /** Every new word cancels the request before it. A long message still has to be read to the end that way. */
    private fun checkReadingGoesOn(): JSONObject {
        val message = "The train leaves at nine and we should be at the station early. ".repeat(28) + "See you"
        LocalQwen.clearContext()
        val whole = LocalQwen.predictBlocking(message)
        LocalQwen.clearContext()
        repeat(6) { LocalQwen.prepare(message); Thread.sleep(whole.elapsedMs / 4) }
        val rest = LocalQwen.predictBlocking(message)
        check(rest.words == whole.words) { "Cancelled requests changed the suggestions: ${whole.words} and ${rest.words}" }
        check(rest.elapsedMs < whole.elapsedMs / 2) { "Cancelled requests lost what was read: ${whole.elapsedMs} and ${rest.elapsedMs} ms" }
        return JSONObject().put("longMessage", message.length).put("ms", whole.elapsedMs).put("msAfterCancelledRequests", rest.elapsedMs)
    }

    fun benchmark(instrumentation: Instrumentation): String {
        QwenModel.init(instrumentation.targetContext)
        check(QwenModel.state.value.gemma.ready) { "Download ${model.label} first" }
        val next = listOf("I will be", "Thanks for sharing the", "אני רוצה לשתות")
        val completions = listOf("See you" to "tom", "I will bring the" to "bo", "אני רוצה לשתות" to "מ")
        val warmup = LocalQwen.predictBlocking("I have a plan")
        check(warmup.words.isNotEmpty() && LocalQwen.status.value.model == model)
        val nextTimes = next.map { sentence ->
            val output = LocalQwen.predictBlocking(sentence)
            check(output.words.isNotEmpty()) { "${model.label} returned no next-word suggestions" }
            output.elapsedMs
        }
        val completionTimes = completions.map { (sentence, prefix) ->
            val output = LocalQwen.predictBlocking(sentence, prefix)
            check(output.words.isNotEmpty() && output.words.all { it.startsWith(prefix, true) }) {
                "${model.label} returned no matching completion for $prefix"
            }
            output.elapsedMs
        }
        val glideTimes = glideFixtures().map { (sentence, words) ->
            val start = SystemClock.elapsedRealtime()
            val scores = rank(sentence, words)
            val elapsed = SystemClock.elapsedRealtime() - start
            check(scores.size == words.size && scores.all { it.isFinite() })
            elapsed
        }
        return JSONObject().put("model", model.label)
            .put("nextWordMs", JSONArray(nextTimes))
            .put("completionMs", JSONArray(completionTimes))
            .put("glideRanking24Ms", JSONArray(glideTimes)).toString()
    }

    private fun glideFixtures(): List<Pair<String, List<String>>> {
        val english = listOf("there", "three", "the", "their", "then", "these", "them", "they",
            "where", "here", "tree", "through", "though", "thought", "thread", "those", "threw",
            "throw", "throat", "threat", "theater", "theory", "theme", "therefore")
        val hebrew = listOf("מים", "שמים", "יין", "מיץ", "חלב", "תה", "קפה", "סודה",
            "משקה", "בירה", "מרק", "מחר", "מפה", "מיד", "מישהו", "משהו", "מתוק",
            "טוב", "שלום", "בוקר", "עכשיו", "לחם", "פרי", "אוכל")
        return listOf("I will be" to english, "My favorite number is" to english, "אני רוצה לשתות" to hebrew)
    }

    /** Identical batches can be replayed against two builds to compare exact scores and wall time. */
    fun glideBenchmark(instrumentation: Instrumentation): String {
        QwenModel.init(instrumentation.targetContext)
        check(QwenModel.state.value.gemma.ready) { "Download ${model.label} first" }
        rank("I have a plan", listOf("for", "and", "now"))
        val batches = glideFixtures().map { (sentence, words) ->
            check(words.size == 24)
            val reference = rank(sentence, words)
            check(reference.size == words.size && reference.all { it.isFinite() })
            val times = List(4) {
                val start = SystemClock.elapsedRealtimeNanos()
                val scores = rank(sentence, words)
                check(scores.contentEquals(reference)) { "Repeated ranking changed for ${model.label}" }
                (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
            }
            JSONObject().put("sentence", sentence).put("ms", JSONArray(times))
                .put("scoreBits", JSONArray(reference.map { it.toRawBits().toString(16) }))
        }
        return JSONObject().put("model", model.label).put("batches", JSONArray(batches)).toString()
    }

    fun glidePruning(instrumentation: Instrumentation): String {
        QwenModel.init(instrumentation.targetContext)
        check(QwenModel.state.value.gemma.ready) { "Download ${model.label} first" }
        val report = glideFixtures().map { (sentence, words) ->
            val all = words.mapIndexed { index, word -> com.yboard.keyboard.text.SwipeDecoder.Candidate(word, index * 0.19f) }
            val eligible = com.yboard.keyboard.text.GlideRanking.eligible(all)
            val expected = rank(sentence, words).copyOf(eligible.size)
            val fullTimes = mutableListOf<Double>()
            val prunedTimes = mutableListOf<Double>()
            var timing: LocalQwen.RankTiming? = null
            repeat(6) {
                val start = SystemClock.elapsedRealtimeNanos()
                check(rank(sentence, eligible.map { it.word }) { phase -> timing = phase }.contentEquals(expected))
                prunedTimes.add((SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
                val after = SystemClock.elapsedRealtimeNanos()
                check(rank(sentence, words).copyOf(eligible.size).contentEquals(expected))
                fullTimes.add((SystemClock.elapsedRealtimeNanos() - after) / 1_000_000.0)
            }
            check(checkNotNull(timing).scoringMs > 0)
            JSONObject().put("candidates", all.size).put("retained", eligible.size)
                .put("fullMs", JSONArray(fullTimes)).put("prunedMs", JSONArray(prunedTimes))
        }
        return JSONArray(report).toString()
    }

    fun rank(sentence: String, candidates: List<String>, onTiming: ((LocalQwen.RankTiming) -> Unit)? = null): DoubleArray {
        val done = CountDownLatch(1)
        var scores: Result<DoubleArray>? = null
        LocalQwen.rank(sentence, candidates, onTiming = onTiming) { scores = it; done.countDown() }
        check(done.await(60, TimeUnit.SECONDS)) { "Ranking timed out" }
        return checkNotNull(scores).getOrThrow()
    }

    private fun checkPreparedRanking(sentence: String, candidates: List<String>, expected: DoubleArray) {
        val prepared = LocalQwen.prepare(sentence)
        val done = CountDownLatch(1)
        var scores: Result<DoubleArray>? = null
        val ranked = LocalQwen.rank(sentence, candidates, prepared) { scores = it; done.countDown() }
        check(ranked == prepared) { "Ranking cancelled its matching context preparation" }
        check(done.await(60, TimeUnit.SECONDS) && checkNotNull(scores).getOrThrow().contentEquals(expected))

        val stale = LocalQwen.prepare("An older sentence")
        val fallback = CountDownLatch(1)
        val replacement = LocalQwen.rank(sentence, candidates, stale) { scores = it; fallback.countDown() }
        check(replacement != stale) { "Ranking reused preparation from another sentence" }
        check(fallback.await(60, TimeUnit.SECONDS) && checkNotNull(scores).getOrThrow().contentEquals(expected))
    }
}
