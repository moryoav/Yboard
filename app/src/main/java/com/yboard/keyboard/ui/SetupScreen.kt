package com.yboard.keyboard.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.R
import com.yboard.keyboard.local.QwenModel
import com.yboard.keyboard.update.UpdateNotifications
import com.yboard.keyboard.voice.ApiKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val OVERVIEW = 0
private val TRY_IT = SetupStep.entries.size + 1
private val SetupStep.page get() = ordinal + 1

/** The request code of a page in Android's settings. It is needed to close the page again. */
private const val ANDROID_PAGE = 1

internal const val MICROPHONE_SILENT = "The microphone is still off. In the settings, tap Permissions, then Microphone, and allow it."

private const val PAGE_MS = 280
private const val DONE_MS = 1_100L
private const val VISIT_MS = 300_000L
private val HEADER = 56.dp

/** Takes you through everything Yboard needs, one page for each step. */
@Composable
fun SetupScreen(onOpen: (Screen) -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity
    val view = LocalView.current
    val focused = LocalWindowInfo.current.isWindowFocused
    val catalog by QwenModel.state.collectAsState()
    var phone by remember { mutableStateOf(Setup.read(context)) }
    var connection by remember { mutableStateOf(Setup.connectionNote(context)) }
    val state = phone.copy(gemma = catalog.gemma.ready)
    var page by rememberSaveable { mutableIntStateOf(OVERVIEW) }
    val step = SetupStep.entries.getOrNull(page - 1)
    val done = step != null && state.done(step)
    // The step Android is asking about right now, and the last one it left open.
    var asked by remember { mutableStateOf<SetupStep?>(null) }
    var missed by remember { mutableStateOf<SetupStep?>(null) }
    val wasOpen = rememberSaveable(page) { !done }
    val microphone = rememberPermissionRequest(Manifest.permission.RECORD_AUDIO)
    val notifications = rememberPermissionRequest(Manifest.permission.POST_NOTIFICATIONS)

    fun show(next: Int) {
        missed = null
        page = next
    }

    /** On to the next open step, or simply to the next one when you look at a finished step again. */
    fun leave(from: SetupStep) {
        val next = if (wasOpen) state.next(from) else SetupStep.entries.getOrNull(from.ordinal + 1)
        // Without Yboard as the keyboard there is nothing to try yet.
        show(next?.page ?: if (state.done(SetupStep.SWITCH)) TRY_IT else OVERVIEW)
    }

    fun ask(about: SetupStep, open: () -> Unit) {
        missed = null
        asked = about
        try {
            open()
        } catch (e: ActivityNotFoundException) {
            asked = null
            missed = about
        }
    }

    @Suppress("DEPRECATION") // Only the plain call lets Yboard close the page again.
    fun visit(about: SetupStep, page: Intent) = ask(about) { activity?.startActivityForResult(page, ANDROID_PAGE) }

    fun act(on: SetupStep) = when (on) {
        SetupStep.KEYBOARD -> visit(on, Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        SetupStep.SWITCH -> ask(on) { context.getSystemService(InputMethodManager::class.java).showInputMethodPicker() }
        SetupStep.GEMMA -> {
            QwenModel.acceptGemmaTerms()
            QwenModel.download(context)
        }
        SetupStep.MICROPHONE ->
            if (microphone.silent) visit(on, appSettings(context)) else ask(on, microphone.ask)
        SetupStep.NOTIFICATIONS ->
            if (notifications.silent || !UpdateNotifications.needsPermission(context)) visit(on, UpdateNotifications.settingsIntent(context))
            else ask(on, notifications.ask)
        SetupStep.UPDATES ->
            visit(on, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)))
    }

    /** Off the main thread, so that the pictures don't stutter. */
    suspend fun look() = withContext(Dispatchers.Default) { Setup.read(context) }

    // Android doesn't tell when you turn something on, so Yboard looks for itself.
    LaunchedEffect(focused) {
        if (focused) {
            delay(150) // Android still writes down your choice while its dialog closes.
            phone = look()
            missed = asked?.takeUnless(phone::done)
            asked = null
            while (true) {
                connection = withContext(Dispatchers.Default) { Setup.connectionNote(context) }
                delay(500)
                phone = look()
            }
        }
        // One of Android's pages is in front. It closes by itself once the step is done.
        withTimeoutOrNull(VISIT_MS) {
            while (asked?.let { look().done(it) } != true) delay(300)
            delay(350)
            activity?.finishActivity(ANDROID_PAGE)
            // Coming back ends this. Otherwise the page had opened another one, which leaves when Yboard comes to the front.
            delay(400)
            activity?.startActivity(Intent(activity, activity.javaClass))
        }
    }

    // A step that gets done shows its check mark for a moment, then the next one comes.
    LaunchedEffect(page, done, focused) {
        if (step != null && done && wasOpen && focused) {
            if (Build.VERSION.SDK_INT >= 30) view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            delay(DONE_MS)
            leave(step)
        }
    }

    BackHandler(enabled = page != OVERVIEW) { show(OVERVIEW) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            AnimatedContent(
                page,
                Modifier.widthIn(max = 560.dp).fillMaxSize(),
                transitionSpec = {
                    val towards = if (targetState > initialState) SlideDirection.Start else SlideDirection.End
                    val enter = slideIntoContainer(towards, tween(PAGE_MS, easing = EaseOut)) { it / 6 } +
                        fadeIn(tween(PAGE_MS - 80, delayMillis = 80))
                    val exit = slideOutOfContainer(towards, tween(PAGE_MS, easing = EaseOut)) { it / 6 } + fadeOut(tween(80))
                    enter togetherWith exit
                },
                label = "setup page",
            ) { shown ->
                when (val shownStep = SetupStep.entries.getOrNull(shown - 1)) {
                    null -> if (shown == OVERVIEW) {
                        // Android's list offers only keyboards that are turned on.
                        SetupOverview(state, catalog.gemma, onStep = {
                            show((if (it == SetupStep.SWITCH && !state.enabled) SetupStep.KEYBOARD else it).page)
                        }, onClose)
                    } else {
                        val needsKey = remember(state.microphone) { state.microphone && ApiKeyStore.get(context) == null }
                        SetupTryIt(
                            catalog.gemma, needsKey, onGemma = { show(SetupStep.GEMMA.page) },
                            onKey = { onOpen(Screen.VOICE) }, onFinish = onClose,
                        )
                    }
                    else -> SetupStepPage(
                        shownStep, state, catalog.gemma,
                        missed = missed == shownStep,
                        silent = if (shownStep == SetupStep.MICROPHONE) microphone.silent else notifications.silent,
                        connection = connection,
                        onAct = { act(shownStep) },
                        onNext = { leave(shownStep) },
                    )
                }
            }
            val header by animateFloatAsState(if (step != null) 1f else 0f, tween(150), label = "setup header")
            if (header > 0f) {
                SetupHeader(page, state, Modifier.widthIn(max = 560.dp).graphicsLayer { alpha = header }) { show(OVERVIEW) }
            }
        }
    }
}

/** The way back and one bar for each step. The current one is longer. */
@Composable
internal fun SetupHeader(page: Int, state: SetupState, modifier: Modifier = Modifier, onBack: () -> Unit) {
    Row(modifier.fillMaxWidth().height(HEADER).padding(start = 8.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(painterResource(R.drawable.ic_back), contentDescription = "All steps") }
        Spacer(Modifier.width(8.dp))
        Row(
            Modifier.weight(1f).clearAndSetSemantics { contentDescription = "Step $page of ${SetupStep.entries.size}" },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SetupStep.entries.forEach { step ->
                val current = step.page == page
                val length by animateFloatAsState(if (current) 2.4f else 1f, tween(PAGE_MS, easing = EaseOut), label = "bar")
                val color by animateColorAsState(
                    if (current || state.done(step)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    tween(PAGE_MS), label = "bar",
                )
                Box(Modifier.weight(length).height(4.dp).background(color, CircleShape))
            }
        }
    }
}

@Composable
internal fun SetupOverview(state: SetupState, gemma: QwenModel.State, onStep: (SetupStep) -> Unit, onClose: () -> Unit) {
    val next = state.next()
    val ready = state.done(SetupStep.SWITCH) && state.gemma
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(28.dp))
            LogoBadge(64)
            Spacer(Modifier.height(18.dp))
            Title(when {
                ready -> "Yboard is set up"
                state.enabled -> "Finish setting up"
                else -> "Welcome to Yboard"
            })
            Words(when {
                next == null -> "Everything is in place. Tap a step to look at it again."
                ready -> "Only optional steps are left."
                state.enabled -> "Go on with the next step, or tap the one you want."
                else -> "A few steps, and you can type. Yboard takes you to the right place in Android each time."
            })
            Spacer(Modifier.height(20.dp))
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Column(Modifier.padding(vertical = 6.dp)) {
                    SetupStep.entries.forEach { step ->
                        StepRow(step, state.done(step), if (step == SetupStep.GEMMA) gemma.summary() else step.summary) { onStep(step) }
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Note(R.drawable.ic_lock, "What you type stays on this phone. Only AI features you use send text, with your own OpenAI key.")
            Spacer(Modifier.height(12.dp))
        }
        Buttons(
            when {
                next == null -> "Done"
                state.enabled -> "Continue"
                else -> "Start"
            },
            onMain = { if (next != null) onStep(next) else onClose() },
            second = "Not now".takeIf { next != null }, onSecond = onClose,
        )
    }
}

private fun QwenModel.State.summary(): String = when {
    downloading -> "Downloading · $percent%"
    !ready && bytes > 0 -> "Paused · $percent%"
    else -> SetupStep.GEMMA.summary
}

@Composable
private fun StepRow(step: SetupStep, done: Boolean, summary: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconBadge(step.icon)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(step.title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        if (done) Icon(painterResource(R.drawable.ic_check_circle), "Done", tint = MaterialTheme.colorScheme.primary)
        else Icon(painterResource(R.drawable.ic_chevron_right), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One step. [missed]: you came back from Android without it. [silent]: Android no longer asks for the permission. */
@Composable
internal fun SetupStepPage(
    step: SetupStep,
    state: SetupState,
    gemma: QwenModel.State = QwenModel.State(),
    missed: Boolean = false,
    silent: Boolean = false,
    connection: String? = null,
    onAct: () -> Unit = {},
    onNext: () -> Unit = {},
) {
    val done = state.done(step)
    val downloading = step == SetupStep.GEMMA && gemma.downloading
    Column(Modifier.fillMaxSize().padding(top = HEADER)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(8.dp))
            // On its side a phone has room for the words only.
            if (LocalConfiguration.current.screenHeightDp >= 480) {
                SetupPicture(step, done)
                Spacer(Modifier.height(24.dp))
            }
            Title(step.title)
            Words(when (step) {
                SetupStep.KEYBOARD -> "Android opens its list of keyboards. Tap the switch next to Yboard, then come back here."
                SetupStep.SWITCH -> "Choose Yboard in the list Android shows. Your other keyboards stay on the phone, so you can switch back at any time."
                SetupStep.GEMMA -> "Gemma is a small language model from Google. It works out which word you swiped and suggests the next one. It runs on your phone, so it works offline and your text stays with you."
                SetupStep.MICROPHONE -> "With voice typing you talk and Yboard writes. It listens after you tap the microphone, until you tap Stop."
                SetupStep.NOTIFICATIONS -> "Yboard isn't in the Play Store, so it tells you itself when a new version is out. Downloads show their progress there too."
                SetupStep.UPDATES -> "Yboard can install its own updates once you allow it. Turn on “Allow from this source”, then come back here. You still confirm every update."
            })
            Spacer(Modifier.height(18.dp))
            if (done) Note(R.drawable.ic_check_circle, step.doneWords, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            else StepNotes(step, gemma, missed, silent, connection)
            Spacer(Modifier.height(12.dp))
        }
        Buttons(
            when {
                done || downloading -> "Next"
                step == SetupStep.KEYBOARD -> "Open the list"
                step == SetupStep.SWITCH -> "Choose Yboard"
                step == SetupStep.GEMMA -> when {
                    gemma.bytes > 0 -> "Resume download"
                    gemma.error != null -> "Try again"
                    else -> "Agree and download"
                }
                step == SetupStep.UPDATES || silent -> "Open settings"
                else -> step.title
            },
            onMain = if (done || downloading) onNext else onAct,
            second = when {
                done || step <= SetupStep.SWITCH -> null
                downloading -> "Pause"
                else -> "Not now"
            },
            onSecond = if (downloading) QwenModel::pause else onNext,
        )
    }
}

private val SetupStep.doneWords get() = when (this) {
    SetupStep.KEYBOARD -> "Yboard is turned on."
    SetupStep.SWITCH -> "Yboard is your keyboard."
    SetupStep.GEMMA -> "Gemma is on this phone."
    SetupStep.MICROPHONE -> "Yboard can use the microphone."
    SetupStep.NOTIFICATIONS -> "Yboard can send you notifications."
    SetupStep.UPDATES -> "Yboard can install its updates."
}

@Composable
private fun ColumnScope.StepNotes(step: SetupStep, gemma: QwenModel.State, missed: Boolean, silent: Boolean, connection: String?) {
    when (step) {
        SetupStep.KEYBOARD -> {
            if (missed) Warning("Yboard is still off. Tap its switch, not its name. On some phones the list is behind “Manage keyboards”.")
            else Note(R.drawable.ic_info, "Android shows one or two warnings, as it does for every keyboard you add. Tap OK.")
            Note(R.drawable.ic_lock, "Yboard keeps what you type on this phone.")
        }
        SetupStep.SWITCH -> if (missed) Warning("Another keyboard is still in use. Choose Yboard in the list.")
        SetupStep.GEMMA -> {
            gemma.error?.let { Warning(it) }
            if (gemma.downloading || gemma.bytes > 0) {
                GemmaProgress(gemma)
                if (gemma.downloading) Words("You can go on. The download continues, even when you leave Yboard.")
                else if (gemma.error == null && connection != null) Note(R.drawable.ic_info, connection)
            } else {
                val size = "${(QwenModel.Variant.GEMMA.size + 500_000) / 1_000_000} MB"
                Note(R.drawable.ic_download, listOfNotNull("$size, downloaded once.", connection).joinToString(" "))
                Note(R.drawable.ic_info, "Until Gemma is here, swiping and next-word suggestions don't work.")
                Note(R.drawable.ic_book, gemmaTerms())
            }
        }
        SetupStep.MICROPHONE -> {
            if (silent) Warning(MICROPHONE_SILENT)
            Note(R.drawable.ic_info, "Voice typing sends the recording to OpenAI and needs your own OpenAI key. You can add the key later under Voice typing (AI).")
        }
        SetupStep.NOTIFICATIONS -> if (silent) Warning("Notifications are still off. You can turn them on in the settings.")
        SetupStep.UPDATES -> if (missed) Warning("Updates are still blocked. Turn on “Allow from this source”, or do it later.")
    }
}

@Composable
private fun gemmaTerms(): AnnotatedString {
    val link = TextLinkStyles(SpanStyle(MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    return buildAnnotatedString {
        append("“Agree and download” means you accept Google's ")
        withLink(LinkAnnotation.Url(QwenModel.GEMMA_TERMS_URL, link)) { append("Gemma Terms of Use") }
        append(", including their use restrictions.")
    }
}

@Composable
private fun GemmaProgress(gemma: QwenModel.State) {
    val percent = gemma.percent
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row {
            Text(
                when {
                    !gemma.downloading -> "Paused · $percent%"
                    percent == 100 -> "Checking the download…"
                    else -> "Downloading · $percent%"
                },
                Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            )
            Text(
                "${gemma.bytes / 1_000_000} of ${QwenModel.Variant.GEMMA.size / 1_000_000} MB",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth())
    }
}

/** The last page, with the keyboard open. */
@Composable
internal fun SetupTryIt(gemma: QwenModel.State, needsKey: Boolean, onGemma: () -> Unit, onKey: () -> Unit, onFinish: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        delay(PAGE_MS.toLong()) // Let the page come in first.
        field.requestFocus()
        keyboard?.show()
    }
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
            Spacer(Modifier.height(24.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                DoneBadge(36)
                Spacer(Modifier.width(14.dp))
                Title(if (gemma.ready) "You're all set" else "You can type now")
            }
            Words(
                if (gemma.ready) "Try it here. Tap the letters, or slide your finger from letter to letter to write a word."
                else "Try it here. Swiping works as soon as Gemma is on your phone."
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().focusRequester(field),
                shape = RoundedCornerShape(18.dp),
                placeholder = { Text("Tap here to try Yboard…") },
            )
            Spacer(Modifier.height(16.dp))
            if (gemma.downloading) GemmaProgress(gemma)
            else if (!gemma.ready) OutlinedButton(onClick = onGemma) { Text("Download Gemma") }
            if (needsKey) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Note(R.drawable.ic_mic, "Voice typing still needs your OpenAI key.", Modifier.weight(1f))
                    TextButton(onClick = onKey) { Text("Add key") }
                }
            }
            Note(R.drawable.ic_text_edit, "Slide on the space bar to move the cursor.")
            Note(R.drawable.ic_emoji, "Hold the comma for emoji.")
            Note(R.drawable.ic_palette, "Themes, size and languages are on the next screen.")
            Spacer(Modifier.height(12.dp))
        }
        Buttons("Finish", onFinish, roomForSecond = false)
    }
}

@Composable
private fun Title(text: String) = Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)

@Composable
private fun Words(text: String) = Text(
    text, Modifier.padding(top = 8.dp),
    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Note(icon: Int, text: String, modifier: Modifier = Modifier) = Note(icon, AnnotatedString(text), modifier)

@Composable
private fun Note(icon: Int, text: AnnotatedString, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurface) {
    Row(modifier.padding(vertical = 7.dp)) {
        Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
    }
}

/** Something didn't work out yet, and what to do about it. */
@Composable
private fun Warning(text: String) {
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Note(
            R.drawable.ic_info, AnnotatedString(text), Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
            MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
private fun Buttons(
    main: String, onMain: () -> Unit,
    second: String? = null, onSecond: () -> Unit = {}, roomForSecond: Boolean = true,
) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 8.dp)) {
        Button(onClick = onMain, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Text(main, style = MaterialTheme.typography.titleMedium)
        }
        // The first button keeps its place on pages without a second one.
        if (roomForSecond) Box(Modifier.fillMaxWidth().heightIn(min = 52.dp), contentAlignment = Alignment.Center) {
            if (second != null) TextButton(onClick = onSecond, modifier = Modifier.fillMaxWidth()) { Text(second) }
        }
    }
}
