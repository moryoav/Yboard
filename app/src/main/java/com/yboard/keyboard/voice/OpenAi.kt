package com.yboard.keyboard.voice

import android.os.SystemClock
import android.util.Log
import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.usage.TokenUsage
import com.yboard.keyboard.usage.UsageStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Talks to OpenAI with the user's own API key. */
object OpenAi {
    const val API = "https://api.openai.com/v1"
    val FILE_MODEL: String get() = Prefs.current.aiModels[AiFeature.FILE].model
    const val SAMPLE_RATE = 24000

    private const val TAG = "YboardVoice"

    private const val SPEECH_PROMPT =
        "Add punctuation automatically, " +
            "even when the speaker does not name it. Use the meaning of the words to place commas and sentence breaks. " +
            "Use commas for lists and introductory clauses, periods after complete statements, and question marks after questions. " +
            "Keep a sentence together through hesitations when the words continue the same thought. " +
            "Decide whether a thought is complete from the words, including words that follow a hesitation. " +
            "Capitalize sentence starts, names, acronyms, and I. Continue a mid-sentence fragment in lowercase. " +
            "Use digits for explicit quantities and HH:mm for unambiguous clock times. Never infer AM or PM. " +
            "Keep spoken editing commands and punctuation names as words, such as new line, delete that, " +
            "scratch that, send, question mark, comma, and period."

    /** Command words the speech model should expect, so "new line" isn't heard as "no line". */
    val SPEECH_KEYWORDS = listOf(
        "new line", "new paragraph", "delete that", "scratch that", "delete that word", "question mark",
        "exclamation mark", "comma", "period", "full stop", "colon", "send", "send it",
        "שורה חדשה", "תמחק את זה", "סימן שאלה", "סימן קריאה", "פסיק", "נקודה", "שלח", "תשלח",
    )

    /** At most this many of your own words go with each request. */
    private const val MAX_VOCABULARY = 60

    /**
     * The speech prompt, plus your own words so names are spelled the way you spell them, and their
     * English / Hebrew spellings ([pairs]) so a name comes out in the language you're speaking.
     */
    fun speechPrompt(
        vocabulary: List<String>,
        pairs: List<Pair<String, String>> = emptyList(),
        languages: List<String> = listOf("en", "he"),
    ): String {
        val language = when (languages.singleOrNull()) {
            "en" -> "English"
            "he" -> "Hebrew"
            else -> "English and Hebrew"
        }
        val sb = StringBuilder("Verbatim phone dictation in $language, never in any other language. $SPEECH_PROMPT")
        sb.append(" Follow this style:")
        if ("en" in languages) {
            sb.append(" If it rains, I'll stay home. I bought milk, bread, and eggs. Are you coming?")
            sb.append(" I bought 3 tickets. I'll pick her up at 22:00.")
        }
        if ("he" in languages) {
            sb.append(" אם ירד גשם, אשאר בבית. קניתי חלב, לחם וביצים. אתה מגיע?")
            sb.append(" קניתי 3 כרטיסים. אאסוף אותה ב-22:00.")
        }
        val words = if (languages.size == 1) {
            (vocabulary + pairs.flatMap { listOf(it.first, it.second) }).distinct()
                .filterNot { Scripts.hasDisallowed(it, languages) }.take(MAX_VOCABULARY)
        } else vocabulary.take(MAX_VOCABULARY)
        if (words.isNotEmpty()) sb.append(" Names and words this person uses (spell them exactly like this): ${words.joinToString(", ")}.")
        val p = if (languages.size == 1) emptyList() else pairs.take(MAX_VOCABULARY)
        if (p.isNotEmpty()) {
            sb.append(" The same names in English and Hebrew: ${p.joinToString(", ") { "${it.first} = ${it.second}" }}.")
            sb.append(" In a Hebrew sentence write them in Hebrew letters; in an English sentence, in English letters.")
        }
        return sb.toString()
    }

    fun speechKeywords(vocabulary: List<String>, pairs: List<Pair<String, String>> = emptyList()): List<String> =
        (SPEECH_KEYWORDS + vocabulary.take(MAX_VOCABULARY) + pairs.take(MAX_VOCABULARY).flatMap { listOf(it.first, it.second) })
            .distinct()


    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** Keep short text features responsive. */
    private val aiHttp: OkHttpClient by lazy { http.newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }
    /**
     * A long recording takes minutes to send over a slow connection. The answer takes longer too, the more [seconds] of
     * speech there are to write. One that stands still ends sooner.
     */
    private fun recordingHttp(seconds: Int): OkHttpClient = http.newBuilder().callTimeout(5, TimeUnit.MINUTES)
        .readTimeout(90L + seconds / 3, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()

    /** Available IDs from this account. Choosing an ID never silently changes another feature. */
    fun models(key: String): List<String> {
        val req = Request.Builder().url("$API/models").header("Authorization", "Bearer $key").build()
        return http.newCall(req).execute().use { r ->
            val body = r.body?.string()
            if (!r.isSuccessful) throw ApiError(r.code, errorMessage(r.code, body))
            val arr = JSONObject(body ?: "{}").optJSONArray("data") ?: return@use emptyList()
            (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }.sorted()
        }
    }

    class ApiError(val code: Int, message: String) : Exception(message)

    /** OpenAI's error text from a JSON error body ({"error": {"message": ...}}). */
    fun errorMessage(code: Int, body: String?): String {
        val msg = try {
            JSONObject(body ?: "").optJSONObject("error")?.optString("message")
        } catch (e: Exception) {
            null
        }
        return msg?.takeIf { it.isNotBlank() } ?: "HTTP $code"
    }

    /** A message a person understands, for errors that stop voice typing. */
    fun friendly(e: Throwable): String = when {
        e is ApiError && (e.code == 401 || e.code == 403) ->
            "OpenAI didn't accept your API key. Check it in Yboard → OpenAI."
        e is ApiError && e.code == 429 ->
            "OpenAI says your account is out of credit or busy. Check your OpenAI billing."
        e is ApiError -> "OpenAI: ${e.message}"
        else -> "Couldn't reach OpenAI. Check your internet connection."
    }

    // ------------------------------------------------------------------ key check

    /** Returns null when the key works, otherwise a short reason. Network call: run off the main thread. */
    fun checkKey(key: String): String? = try {
        val req = Request.Builder().url("$API/models").header("Authorization", "Bearer $key").build()
        http.newCall(req).execute().use { r ->
            when {
                r.isSuccessful -> null
                r.code == 401 || r.code == 403 -> "OpenAI didn't accept this key."
                r.code == 429 -> "The key works, but OpenAI says the account is out of credit or busy."
                else -> "OpenAI answered: " + errorMessage(r.code, r.body?.string())
            }
        }
    } catch (e: Exception) {
        "Couldn't reach OpenAI. Check your internet connection."
    }

    // ------------------------------------------------------------- recorded dictation

    fun transcribeFile(
        key: String, wav: ByteArray, languages: List<String>, context: String, vocabulary: List<String> = emptyList(),
        pairs: List<Pair<String, String>> = emptyList(),
    ): String {
        val model = FILE_MODEL
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("prompt", (speechPrompt(vocabulary, pairs, languages) + " " + context.takeLast(200)).trim())
        languages.forEach { body.addFormDataPart("languages[]", it) }
        speechKeywords(vocabulary, pairs).filterNot { Scripts.hasDisallowed(it, languages) }
            .forEach { body.addFormDataPart("keywords[]", it) }
        val req = Request.Builder().url("$API/audio/transcriptions")
            .header("Authorization", "Bearer $key")
            .post(body.build())
            .build()
        val started = SystemClock.elapsedRealtime()
        val seconds = Wav.seconds(wav, SAMPLE_RATE)
        recordingHttp(seconds.toInt()).newCall(req).execute().use { response ->
            val text = response.body?.string()
            val ms = SystemClock.elapsedRealtime() - started
            if (!response.isSuccessful) {
                Log.w(TAG, "transcribe -> HTTP ${response.code} in ${ms}ms")
                throw ApiError(response.code, errorMessage(response.code, text))
            }
            Log.i(TAG, "transcribe -> OK in ${ms}ms")
            val result = JSONObject(text ?: "{}")
            UsageStore.record(AiFeature.FILE, model, TokenUsage.parse(result.optJSONObject("usage"), seconds))
            return result.getString("text").trim()
        }
    }

    private val REVIEW_INSTRUCTIONS = """
        You edit a keyboard draft after a complete voice recording. The input contains text before the cursor,
        selected text, text after the cursor, and the complete transcript. Return the entire revised field in
        draft. Ordinary dictation goes at the selection or cursor. Fit its spacing, capitalization and punctuation
        to the surrounding text, especially when it belongs in the middle of a sentence. Preserve unrelated
        wording, line breaks, punctuation, and language on both sides of the cursor.

        Keep spoken requests as dictation, including requests to draft a reply, answer a question, or take
        an action, unless the speaker clearly asks the keyboard to edit or format the current draft or words
        already dictated in the same recording.
        Apply editing and formatting instructions directed at the keyboard, in the order spoken. Commands
        can refer to existing text or earlier dictation, and can be in English or Hebrew regardless of the
        language of the draft. Omit the command words from the result. If a command removes a terminal mark
        from newly dictated words, omit that ending punctuation even if transcription used a different mark.
        Keep reported instructions as dictation. Restore quotation marks when a speaker clearly quotes exact
        words and the transcription left the marks out. Skip incomplete, ambiguous or
        missing-target edits. Keep any ordinary dictation from the same recording. Only revise draft text.
        Use plain digits for spoken quantities and decimals, without thousands separators, and keep idioms.
        When asked to write a number in digits, convert the number in the draft. Preserve times already in
        digits and use HH:mm for unambiguous spoken clock times. Use an actual
        line break for a spoken new line. Preserve the speaker's wording whenever they have not asked for a change.

        Existing draft: I checked the order. Delivery is on Monday.
        Transcript: Remove the last sentence.
        Revised draft: I checked the order.

        Existing draft: The deposit was 200 pounds.
        Transcript: Change pounds to shekels.
        Revised draft: The deposit was 200 shekels.

        Existing draft: היא מגיעה היום?
        Transcript: Remove the question mark.
        Revised draft: היא מגיעה היום

        Existing draft is empty.
        Transcript: It costs eight hundred and twenty dollars. Change dollars to euros.
        Revised draft: It costs 820 euros.

        Existing draft: The tuition is five thousand shekels a month.
        Transcript: Write five thousand in numbers, not in words.
        Revised draft: The tuition is 5000 shekels a month.

        Existing draft: He left a note.
        Transcript: The note said, delete the last sentence.
        Revised draft: He left a note. The note said, "Delete the last sentence."

        Existing draft: ניפגש ביום רביעי.
        Transcript: Replace Wednesday with
        Revised draft: ניפגש ביום רביעי.

        Before cursor: "Please bring "
        Selected: milk
        After cursor: " for tomorrow."
        Transcript: bread
        Revised draft: Please bring bread for tomorrow.

        Before cursor: We need to buy
        After cursor: " for dinner."
        Transcript: Fresh bread.
        Revised draft: We need to buy fresh bread for dinner.
    """.trimIndent()

    fun reviewRequestJson(
        model: String, draft: VoiceDraft, transcript: String, effort: String?, serviceTier: String? = null,
    ): String {
        val input = JSONObject()
            .put("before_cursor", draft.before)
            .put("selected_text", draft.selected)
            .put("after_cursor", draft.after)
            .put("transcript", transcript)
        val schema = JSONObject().put("type", "object")
            .put("properties", JSONObject().put("draft", JSONObject().put("type", "string")))
            .put("required", JSONArray().put("draft"))
            .put("additionalProperties", false)
        return JSONObject()
            .put("model", model)
            .put("input", JSONArray()
                .put(JSONObject().put("role", "system").put("content", REVIEW_INSTRUCTIONS))
                .put(JSONObject().put("role", "user").put("content", input.toString())))
            .put("text", JSONObject().put("format", JSONObject()
                .put("type", "json_schema").put("name", "dictation_review").put("strict", true).put("schema", schema)))
            .put("max_output_tokens", 32_768)
            .put("store", false)
            .apply { if (effort != null) put("reasoning", JSONObject().put("effort", effort)) }
            .apply { if (serviceTier != null) put("service_tier", serviceTier) }
            .toString()
    }

    fun reviewDraft(key: String, draft: VoiceDraft, transcript: String, model: AiModel): String {
        val request = reviewRequestJson(model.model, draft, transcript, model.reasoning, model.serviceTier)
        // It writes the whole text, and people say about 15 characters in a second.
        val answer = textFeature(AiFeature.REVIEW, key, model, request, recordingHttp((draft.text.length + transcript.length) / 15))
        return JSONObject(answer).opt("draft") as? String ?: throw ApiError(0, "Invalid revised draft")
    }


    /** The model's text from a /v1/responses reply. */
    fun outputText(response: JSONObject): String? {
        response.optString("output_text").takeIf { it.isNotEmpty() }?.let { return it }
        val out = response.optJSONArray("output") ?: return null
        for (i in 0 until out.length()) {
            val item = out.optJSONObject(i) ?: continue
            if (item.optString("type") != "message") continue
            val content = item.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val c = content.optJSONObject(j) ?: continue
                if (c.optString("type") == "output_text") return c.optString("text")
            }
        }
        return null
    }

    // ------------------------------------------------------- emoji sprinkle ✨

    private val SPRINKLE_INSTRUCTIONS = """
        You add fitting emojis to a message someone is about to send from their phone, in English or Hebrew.
        Keep all of their text exactly as it is: the same words, spelling, punctuation, spaces and line breaks,
        in the same order. Only insert emojis. Put each emoji right after the words it fits, or at the end of a
        sentence. Use about one or two emojis per sentence and no more than 6 in total. Match the mood.
        Never add words, and never answer or comment on the message.
        Examples: "happy birthday dana" -> "happy birthday dana 🎉🎂🥳". "נתראה מחר בים" -> "נתראה מחר בים 🏖️".
    """.trimIndent()

    private val TEXT_SCHEMA: JSONObject
        get() = JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().put("text", JSONObject().put("type", "string")))
            .put("required", JSONArray().put("text"))
            .put("additionalProperties", false)

    fun sprinkleRequestJson(model: String, text: String, effort: String?, serviceTier: String? = null): String {
        val body = JSONObject()
            .put("model", model)
            .put("input", JSONArray()
                .put(JSONObject().put("role", "system").put("content", SPRINKLE_INSTRUCTIONS))
                .put(JSONObject().put("role", "user").put("content", JSONObject().put("text", text).toString())))
            .put("text", JSONObject().put("format", JSONObject()
                .put("type", "json_schema").put("name", "with_emojis").put("strict", true).put("schema", TEXT_SCHEMA)))
            .put("max_output_tokens", 3000)
            .put("store", false)
        if (effort != null) body.put("reasoning", JSONObject().put("effort", effort))
        if (serviceTier != null) body.put("service_tier", serviceTier)
        return body.toString()
    }

    /** [text] with emojis added. Network call: run off the main thread. */
    fun sprinkle(key: String, text: String): String {
        val choice = Prefs.current.aiModels[AiFeature.SPRINKLE]
        val request = sprinkleRequestJson(choice.model, text, choice.reasoning, choice.serviceTier)
        val out = textFeature(AiFeature.SPRINKLE, key, choice, request)
        return JSONObject(out).optString("text")
    }

    // ------------------------------------------------ names in both languages

    private val SPELLING_INSTRUCTIONS = """
        A person keeps a list of their own words: names, nicknames, brands and slang. For each word you get,
        give how it is written in the other language: English letters -> Hebrew letters, Hebrew letters ->
        English letters, the way Israelis usually write it (Yoav -> יואב, יואב -> Yoav, WhatsApp -> וואטסאפ).
        Names are written by sound, not translated. If one of the person's other words ("their_words") is the
        same name in the other language, use exactly that spelling.
    """.trimIndent()

    private val SPELLING_SCHEMA: JSONObject
        get() = JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().put("pairs", JSONObject()
                .put("type", "array")
                .put("items", JSONObject()
                    .put("type", "object")
                    .put("properties", JSONObject()
                        .put("word", JSONObject().put("type", "string"))
                        .put("other", JSONObject().put("type", "string")))
                    .put("required", JSONArray().put("word").put("other"))
                    .put("additionalProperties", false))))
            .put("required", JSONArray().put("pairs"))
            .put("additionalProperties", false)

    fun spellingRequestJson(
        model: String, words: List<String>, theirWords: List<String>, effort: String?, serviceTier: String? = null,
    ): String {
        val user = JSONObject().put("words", JSONArray(words)).put("their_words", JSONArray(theirWords))
        val body = JSONObject()
            .put("model", model)
            .put("input", JSONArray()
                .put(JSONObject().put("role", "system").put("content", SPELLING_INSTRUCTIONS))
                .put(JSONObject().put("role", "user").put("content", user.toString())))
            .put("text", JSONObject().put("format", JSONObject()
                .put("type", "json_schema").put("name", "spellings").put("strict", true).put("schema", SPELLING_SCHEMA)))
            .put("max_output_tokens", 2000)
            .put("store", false)
        if (effort != null) body.put("reasoning", JSONObject().put("effort", effort))
        if (serviceTier != null) body.put("service_tier", serviceTier)
        return body.toString()
    }

    /** Each of [words] written in the other language (word -> other spelling). Network call. */
    fun otherSpellings(key: String, words: List<String>, theirWords: List<String>): Map<String, String> {
        val choice = Prefs.current.aiModels[AiFeature.SPELLING]
        val request = spellingRequestJson(choice.model, words, theirWords, choice.reasoning, choice.serviceTier)
        val out = textFeature(AiFeature.SPELLING, key, choice, request)
        val arr = JSONObject(out).optJSONArray("pairs") ?: return emptyMap()
        val asked = words.toSet()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val w = o.optString("word").trim()
            val other = o.optString("other").trim()
            if (w in asked && other.isNotEmpty() && other != w && other.length <= 40) w to other else null
        }.toMap()
    }

    private fun textFeature(
        feature: AiFeature, key: String, choice: AiModel, json: String, client: OkHttpClient = aiHttp,
    ): String {
        try {
            return responsesCall(feature, key, choice.model, choice.reasoning, json, client)
        } catch (e: Exception) {
            if (e is ApiError) AiStatus.report(feature, "${choice.model}: ${friendly(e)}")
            else AiStatus.report(feature, "${choice.model}: request interrupted or timed out")
            throw e
        }
    }

    /** One /v1/responses call; returns the model's text. */
    private fun responsesCall(
        feature: AiFeature, key: String, model: String, effort: String?, json: String, client: OkHttpClient,
    ): String {
        val req = Request.Builder().url("$API/responses")
            .header("Authorization", "Bearer $key")
            .post(json.toRequestBody("application/json".toMediaType()))
            .build()
        val t0 = SystemClock.elapsedRealtime()
        var recorded = false
        var possiblyBilled = true
        try { client.newCall(req).execute().use { r ->
            val text = r.body?.string()
            val ms = SystemClock.elapsedRealtime() - t0
            if (!r.isSuccessful) {
                possiblyBilled = false
                val msg = errorMessage(r.code, text)
                Log.w(TAG, "ai $model effort=$effort -> HTTP ${r.code} in ${ms}ms")
                throw ApiError(r.code, msg)
            }
            val root = JSONObject(text ?: "{}")
            // The speed OpenAI really used. A busy moment can turn a Fast request into a normal one, at the normal price.
            val served = root.optString("service_tier", "default")
            UsageStore.record(feature, root.optString("model").ifBlank { model }, TokenUsage.parse(root.optJSONObject("usage")), served)
            recorded = true
            Log.i(TAG, "ai $model effort=$effort tier=$served -> OK in ${ms}ms, status=${root.optString("status")}")
            if (feature == AiFeature.REVIEW && root.optString("status") != "completed") {
                throw ApiError(0, "The dictation review ended early.")
            }
            val answer = outputText(root) ?: throw ApiError(0, "empty answer")
            // Up to GPT-5.6, OpenAI calls Fast mode by its old name in the reply.
            val fast = served == "fast" || served == "priority"
            AiStatus.report(feature, "$model: replied in $ms ms" + if (fast) " in Fast mode" else "")
            return answer
        } } finally {
            if (possiblyBilled && !recorded) UsageStore.record(feature, model, TokenUsage(reported = false))
        }
    }
}
