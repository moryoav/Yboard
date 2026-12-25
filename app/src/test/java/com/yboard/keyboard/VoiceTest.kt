package com.yboard.keyboard

import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.voice.ApiKeyStore
import com.yboard.keyboard.voice.OpenAi
import com.yboard.keyboard.voice.VoiceDraft
import com.yboard.keyboard.voice.Wav
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VoiceTest {
    @Test fun reviewRequestContainsTheWholeDraftAndTranscript() {
        val draft = VoiceDraft("Bring milk for tomorrow.", 6, 10)
        val spoken = "Bread instead. And change tomorrow to Friday."
        val choice = YboardSettings().aiModels[AiFeature.REVIEW]
        val json = JSONObject(OpenAi.reviewRequestJson(choice.model, draft, spoken, choice.reasoning))
        assertEquals("gpt-6-luna", json.getString("model"))
        assertEquals("high", json.getJSONObject("reasoning").getString("effort"))
        assertFalse(json.getBoolean("store"))
        val format = json.getJSONObject("text").getJSONObject("format")
        assertTrue(format.getBoolean("strict"))
        assertEquals("draft", format.getJSONObject("schema").getJSONArray("required").getString(0))
        val input = json.getJSONArray("input")
        val instructions = input.getJSONObject(0).getString("content")
        assertTrue(instructions.contains("Remove the question mark."))
        assertTrue(instructions.contains("It costs 820 euros."))
        val fields = JSONObject(input.getJSONObject(1).getString("content"))
        assertEquals("Bring ", fields.getString("before_cursor"))
        assertEquals("milk", fields.getString("selected_text"))
        assertEquals(" for tomorrow.", fields.getString("after_cursor"))
        assertEquals(spoken, fields.getString("transcript"))
    }

    @Test fun reviewRequestUsesTheSelectedReasoning() {
        val draft = VoiceDraft("", 0, 0)
        val selection = AiModel("gpt-6.2-sol", "low")
        val custom = JSONObject(OpenAi.reviewRequestJson(selection.model, draft, "Hello", selection.reasoning))
        assertEquals("gpt-6.2-sol", custom.getString("model"))
        assertEquals("low", custom.getJSONObject("reasoning").getString("effort"))
        val noReasoning = OpenAi.reviewRequestJson("gpt-4o", draft, "Hello", null)
        assertFalse(JSONObject(noReasoning).has("reasoning"))
    }

    @Test fun fastModeIsRequestedOnlyWhenTickedForAModelThatHasIt() {
        fun tier(choice: AiModel): Any? = listOf(
            OpenAi.reviewRequestJson(choice.model, VoiceDraft("", 0, 0), "Hello", choice.reasoning, choice.serviceTier),
            OpenAi.sprinkleRequestJson(choice.model, "Hello", choice.reasoning, choice.serviceTier),
            OpenAi.spellingRequestJson(choice.model, listOf("Yoav"), emptyList(), choice.reasoning, choice.serviceTier),
        ).map { JSONObject(it).opt("service_tier") }.distinct().single()
        assertEquals("fast", tier(AiModel("gpt-6-luna", "high", fast = true)))
        assertEquals("fast", tier(AiModel("gpt-6-luna-2026-10-26", "high", fast = true)))
        assertNull(tier(AiModel("gpt-6-luna", "high")))
        assertNull(tier(AiModel("gpt-5.4-nano", "low", fast = true)))
    }

    @Test fun speechPromptKeepsTheWordsNeededForReview() {
        val prompt = OpenAi.speechPrompt(emptyList())
        assertTrue(prompt.contains("Add punctuation automatically"))
        assertTrue(prompt.contains("Keep a sentence together through hesitations"))
        assertTrue(prompt.contains("Keep spoken editing commands and punctuation names as words"))
        assertTrue(prompt.contains("I bought 3 tickets. I'll pick her up at 22:00."))
        assertTrue(prompt.contains("קניתי 3 כרטיסים. אאסוף אותה ב-22:00."))
    }

    @Test fun wavContainsTheWholeMonoPcmRecording() {
        val pcm = ByteArray(4_800) { it.toByte() }
        val wav = Wav.encode(pcm, OpenAi.SAMPLE_RATE)
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals(wav.size - 8, header.getInt(4))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(24_000, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size, header.getInt(40))
        assertArrayEquals(pcm, wav.copyOfRange(Wav.HEADER_BYTES, wav.size))
    }

    @Test fun apiKeysStayOutOfClipboardHistory() {
        assertTrue(ApiKeyStore.looksLikeSecret("sk-proj-" + "x".repeat(32) + "wXy4"))
        assertTrue(ApiKeyStore.looksLikeSecret("AIza" + "a".repeat(35)))
        assertFalse(ApiKeyStore.looksLikeSecret("see you tomorrow at the park"))
        assertFalse(ApiKeyStore.looksLikeSecret("https://example.com"))
        assertEquals("sk-abc123", ApiKeyStore.clean("  \"sk-abc\n123\" "))
        assertEquals("sk-pr…wXy4", ApiKeyStore.masked("sk-proj-" + "x".repeat(32) + "wXy4"))
    }
}
