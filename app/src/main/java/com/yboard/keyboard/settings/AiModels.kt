package com.yboard.keyboard.settings

import com.yboard.keyboard.usage.UsagePricing
import org.json.JSONObject

enum class AiFeature(
    val title: String,
    val defaultModel: String,
    val text: Boolean = true,
    val defaultEffort: String = "none",
) {
    PREDICTION("Next-word predictions", "gpt-6-luna"),
    REVIEW("Dictation review", "gpt-6-luna", defaultEffort = "high"),
    // Retain the old identifiers for the usage history and saved preferences.
    COMMAND("Voice commands", "gpt-6.1-terra"),
    SPRINKLE("Emoji sprinkle", "gpt-6.1-terra"),
    SPELLING("Name spellings", "gpt-6.1-terra"),
    LIVE("Live transcription", "gpt-live-transcribe", false),
    FILE("Recorded transcription", "gpt-transcribe", false),
    STICKER("Sticker images", "gpt-image-2.6-flare", false, defaultEffort = "low"),
}

data class AiModel(val model: String, val effort: String = "none", val fast: Boolean = false) {
    /** Non-reasoning models do not accept a reasoning parameter. */
    val reasoning: String? get() = effort.takeUnless {
        it == "default" || model.startsWith("gpt-4") || model.startsWith("gpt-image") || model.contains("transcrib") || model == "whisper-1"
    }

    /** OpenAI's Fast mode, only for models that have it. */
    val serviceTier: String? get() = "fast".takeIf { fast && UsagePricing.fastFactor(model) != null }
}

data class AiModels(val choices: Map<AiFeature, AiModel> = emptyMap()) {
    operator fun get(feature: AiFeature): AiModel = choices[feature] ?: AiModel(feature.defaultModel, feature.defaultEffort)
    fun with(feature: AiFeature, choice: AiModel) = copy(choices = choices + (feature to choice))
    fun toJson() = JSONObject().apply {
        choices.forEach { (feature, choice) ->
            put(feature.name, JSONObject().put("model", choice.model).put("effort", choice.effort)
                .apply { if (choice.fast) put("fast", true) })
        }
    }

    companion object {
        val efforts = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "default")
        fun effortsFor(model: String) = when {
            model.startsWith("gpt-6.2") || model.startsWith("gpt-6.1-sol") -> efforts - setOf("none", "minimal")
            model.startsWith("gpt-6") -> efforts - "minimal"
            else -> efforts
        }
        fun fromJson(o: JSONObject?): AiModels {
            if (o == null) return AiModels()
            return AiModels(AiFeature.entries.mapNotNull { feature ->
                val entry = o.optJSONObject(feature.name) ?: return@mapNotNull null
                val model = entry.optString("model").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                feature to AiModel(model, entry.optString("effort").takeIf { it in efforts } ?: feature.defaultEffort,
                    entry.optBoolean("fast"))
            }.toMap())
        }
    }
}
