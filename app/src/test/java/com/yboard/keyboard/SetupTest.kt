package com.yboard.keyboard

import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.ui.SetupState
import com.yboard.keyboard.ui.SetupStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTest {

    @Test
    fun aNewPhoneGoesThroughEveryStepInOrder() {
        var state = SetupState()
        val order = mutableListOf<SetupStep>()
        while (true) {
            val step = state.next() ?: break
            order += step
            state = when (step) {
                SetupStep.KEYBOARD -> state.copy(enabled = true)
                SetupStep.SWITCH -> state.copy(selected = true)
                SetupStep.GEMMA -> state.copy(gemma = true)
                SetupStep.MICROPHONE -> state.copy(microphone = true)
                SetupStep.NOTIFICATIONS -> state.copy(notifications = true)
                SetupStep.UPDATES -> state.copy(updates = true)
            }
            assertTrue(state.done(step))
        }
        assertEquals(SetupStep.entries, order)
    }

    @Test
    fun finishedStepsAreSkipped() {
        // Android 12 and older allow notifications from the start.
        val state = SetupState(enabled = true, selected = true, notifications = true)
        assertEquals(SetupStep.GEMMA, state.next())
        assertEquals(SetupStep.UPDATES, state.next(SetupStep.MICROPHONE))
    }

    @Test
    fun aSkippedStepIsOfferedAgainOnlyFromTheStart() {
        val state = SetupState(enabled = true, selected = true)
        assertEquals(SetupStep.MICROPHONE, state.next(SetupStep.GEMMA))
        assertNull(state.next(SetupStep.UPDATES))
        assertEquals(SetupStep.GEMMA, state.next())
    }

    @Test
    fun aKeyboardThatWasTurnedOffIsNotInUse() {
        val state = SetupState(enabled = false, selected = true)
        assertFalse(state.done(SetupStep.SWITCH))
        assertEquals(SetupStep.KEYBOARD, state.next())
    }

    @Test
    fun downloadProgressIsAPercentageOfGemma() {
        val size = QwenModel.Variant.GEMMA.size
        assertEquals(0, QwenModel.State().percent)
        assertEquals(50, QwenModel.State(bytes = size / 2 + 1).percent)
        assertEquals(99, QwenModel.State(bytes = size - 1).percent)
        assertEquals(100, QwenModel.State(bytes = size).percent)
    }
}
