package com.yboard.keyboard

import com.yboard.keyboard.settings.AiFeature
import com.yboard.keyboard.settings.AiModel
import com.yboard.keyboard.settings.AiModels
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.voice.VoiceDraft
import org.junit.Assert.*
import org.junit.Test

class VoiceReliabilityTest {
    @Test fun oldSettingsKeepLanguageAndStartUsingLunaHighForReview() {
        val previous = """{"voiceLanguages":"he","voiceCommands":false,"aiModels":{"COMMAND":{"model":"gpt-6.1-terra","effort":"low"}}}"""
        val settings = YboardSettings.fromJson(previous)
        assertEquals(listOf("he"), settings.voiceLanguageList)
        assertEquals(AiModel("gpt-transcribe"), settings.aiModels[AiFeature.FILE])
        assertEquals(AiModel("gpt-6-luna", "high"), settings.aiModels[AiFeature.REVIEW])
        assertEquals(AiModel("gpt-6.1-terra", "low"), settings.aiModels[AiFeature.COMMAND])
    }

    @Test fun customReviewChoiceSurvivesRestartWithoutChangingOtherModels() {
        val config = AiModels()
            .with(AiFeature.REVIEW, AiModel("gpt-6.2-sol", "low"))
            .with(AiFeature.FILE, AiModel("gpt-transcribe"))
        val settings = YboardSettings(voiceLanguages = "en", aiModels = config)
        assertEquals(settings, YboardSettings.fromJson(settings.toJson()))
        assertTrue("high" in AiModels.effortsFor("gpt-6-luna"))
        assertFalse("none" in AiModels.effortsFor("gpt-6.2-sol"))
    }

    @Test fun fastModeSurvivesRestartAndStaysOffInOldSettings() {
        val chosen = YboardSettings(aiModels = AiModels().with(AiFeature.REVIEW, AiModel("gpt-6-luna", "high", fast = true)))
        assertEquals(chosen, YboardSettings.fromJson(chosen.toJson()))
        val old = YboardSettings.fromJson("""{"aiModels":{"REVIEW":{"model":"gpt-6-luna","effort":"high"}}}""")
        assertEquals(AiModel("gpt-6-luna", "high", fast = false), old.aiModels[AiFeature.REVIEW])
    }

    @Test fun reviewChangesOnlyTheNecessaryRange() {
        val original = "Here is the price.\n5000 dollars. תודה"
        val revised = "Here is the price.\n5000 euros. תודה"
        val draft = VoiceDraft(original, 0, 0)
        val change = draft.changeTo(revised)!!
        assertEquals(revised, original.replaceRange(change.start, change.end, change.insert))
        assertEquals("dollar", original.substring(change.start, change.end))
        assertEquals("euro", change.insert)
        assertNull(draft.changeTo(original))
    }

    @Test fun reviewCanReplaceEmojiWithoutSplittingAUnicodeCharacter() {
        val old = "🙏 תודה"
        val draft = VoiceDraft(old, old.length, old.length)
        assertEquals(VoiceDraft.Change(0, 2, "🙂"), draft.changeTo("🙂 תודה"))
        val sameLead = "😀 תודה"
        assertEquals(VoiceDraft.Change(0, 2, "😁"), VoiceDraft(sameLead, 0, 0).changeTo("😁 תודה"))
    }

    @Test fun reviewCanClearTheDraftOrInsertIntoAnEmptyField() {
        assertEquals(VoiceDraft.Change(0, 2, ""), VoiceDraft("hi", 2, 2).changeTo(""))
        assertEquals(VoiceDraft.Change(0, 0, "Hello"), VoiceDraft("", 0, 0).changeTo("Hello"))
    }
}
