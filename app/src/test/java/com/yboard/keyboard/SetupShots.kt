package com.yboard.keyboard

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.ui.SetupHeader
import com.yboard.keyboard.ui.SetupOverview
import com.yboard.keyboard.ui.SetupState
import com.yboard.keyboard.ui.SetupStep
import com.yboard.keyboard.ui.SetupStepPage
import com.yboard.keyboard.ui.SetupTryIt
import org.junit.Rule
import org.junit.Test

private val typing = SetupState(enabled = true, selected = true)
private val downloading = QwenModel.State(downloading = true, bytes = 82_000_000)

@Composable
private fun Page(content: @Composable () -> Unit) = Wrap {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background, content = content)
}

@Composable
private fun Step(
    step: SetupStep, state: SetupState, gemma: QwenModel.State = QwenModel.State(),
    missed: Boolean = false, silent: Boolean = false, connection: String? = null,
) = Page {
    Box {
        SetupStepPage(step, state, gemma, missed, silent, connection)
        SetupHeader(step.ordinal + 1, state) {}
    }
}

class SetupShotsLight {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "android:Theme.Material.Light.NoActionBar")

    @Test fun welcome() = paparazzi.snapshot { Page { SetupOverview(SetupState(), QwenModel.State(), {}, {}) } }
    @Test fun keyboard() = paparazzi.snapshot { Step(SetupStep.KEYBOARD, SetupState()) }
    @Test fun keyboardMissed() = paparazzi.snapshot { Step(SetupStep.KEYBOARD, SetupState(), missed = true) }
    @Test fun switch() = paparazzi.snapshot { Step(SetupStep.SWITCH, SetupState(enabled = true)) }
    @Test fun gemma() = paparazzi.snapshot { Step(SetupStep.GEMMA, typing, connection = "You're using mobile data right now.") }
    @Test fun gemmaDownloading() = paparazzi.snapshot { Step(SetupStep.GEMMA, typing, downloading) }
    @Test fun microphone() = paparazzi.snapshot { Step(SetupStep.MICROPHONE, typing, silent = true) }
    @Test fun notifications() = paparazzi.snapshot { Step(SetupStep.NOTIFICATIONS, typing) }
    @Test fun updates() = paparazzi.snapshot { Step(SetupStep.UPDATES, typing) }
    @Test fun tryIt() = paparazzi.snapshot { Page { SetupTryIt(downloading, needsKey = true, {}, {}, {}) } }
}

class SetupShotsDark {
    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(nightMode = NightMode.NIGHT),
        theme = "android:Theme.Material.NoActionBar",
    )

    @Test fun overview() = paparazzi.snapshot { Page { SetupOverview(typing, downloading, {}, {}) } }
    @Test fun gemmaFailed() = paparazzi.snapshot {
        Step(SetupStep.GEMMA, typing, QwenModel.State(bytes = 82_000_000, error = "No connection to the download server. Check your internet and try again."))
    }
    @Test fun done() = paparazzi.snapshot { Step(SetupStep.KEYBOARD, SetupState(enabled = true)) }
}
