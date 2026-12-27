package com.yboard.keyboard.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.ui.theme.YboardTheme
import com.yboard.keyboard.update.AppUpdater
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen(val title: String) {
    HOME("Yboard"),
    SETUP("Setup guide"),
    THEMES("Themes"),
    CUSTOMIZE("Customize look"),
    LAYOUT("Layout & size"),
    TOOLBAR("Toolbar"),
    TYPING("Typing"),
    SWIPE_TRAIL("Swipe trail"),
    TYPING_DIAGNOSTICS("Typing diagnostics"),
    SOUND("Sound & vibration"),
    LANGUAGES("Languages"),
    VOICE("Voice typing"),
    AI_MODELS("OpenAI"),
    AI_USAGE("Usage & cost"),
    WORDS("Words"),
    SHORTCUTS("Text shortcuts"),
    MY_WORDS("My words"),
    LEARNED_WORDS("Learned words"),
    BACKUP("Backup & restore"),
    ABOUT("About"),
}

class MainActivity : ComponentActivity() {
    /** A screen the keyboard asked to open (e.g. Voice typing when the key is missing). */
    private val openRequest = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        lifecycleScope.launch(Dispatchers.IO) {
            AppUpdater.removeInstalledUpdateApks(applicationContext)
        }
        enableEdgeToEdge()
        // When Android restores the app, it hands over the old intent again. What that asked for is done.
        if (savedInstanceState == null) handleLaunchRequest(intent)
        setContent {
            YboardTheme {
                YboardSettingsApp(openRequest)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        visible = true
    }

    override fun onStop() {
        visible = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLaunchRequest(intent)
        setIntent(intent)
    }

    private fun handleLaunchRequest(intent: Intent?) {
        intent?.getStringExtra(EXTRA_OPEN)?.let { openRequest.value = it }
        intent?.getStringExtra(EXTRA_MESSAGE)?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
        intent?.removeExtra(EXTRA_OPEN)
        intent?.removeExtra(EXTRA_MESSAGE)
    }

    companion object {
        /** Whether the app is on screen right now. */
        var visible = false
            private set
        const val EXTRA_OPEN = "open"
        /** Why the keyboard opened the app. */
        const val EXTRA_MESSAGE = "message"
        const val OPEN_VOICE = "voice"
        const val OPEN_ABOUT = "about"
        const val OPEN_UPDATES = "updates"
        const val OPEN_DOWNLOAD = "download"
        const val OPEN_OPENAI = "openai"
        const val OPEN_GEMMA = "gemma"
        const val OPEN_TYPING = "typing"
    }
}

@Composable
fun YboardSettingsApp(openRequest: MutableState<String?> = mutableStateOf(null)) {
    val settings by Prefs.state.collectAsState()
    val context = LocalContext.current
    var stackNames by rememberSaveable {
        mutableStateOf(listOfNotNull(Screen.HOME.name, Screen.SETUP.name.takeIf { Setup.opensByItself(context) }))
    }
    val stack = stackNames.map { Screen.valueOf(it) }
    val top = stack.last()
    val below = stack.getOrNull(stack.size - 2)
    // Keeps each screen's scroll position etc. while another screen is on top of it.
    val saved = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    /** 0 = the top screen is in place; 1 = it has slid off and the screen below shows. */
    val slide = remember { Animatable(0f) }
    /** 1 = slides to the right (back swipe from the left edge), -1 = to the left (from the right edge). */
    var side by remember { mutableFloatStateOf(1f) }
    var moving by remember { mutableStateOf(false) }
    var searchTarget by remember { mutableStateOf<String?>(null) }
    var updateRequest by remember { mutableStateOf<String?>(null) }

    fun open(s: Screen, target: String? = null) {
        if (moving || top == s) return
        searchTarget = target
        side = 1f
        stackNames = stackNames + s.name
        moving = true
        scope.launch {
            try {
                slide.snapTo(1f)
                slide.animateTo(0f, tween(SLIDE_IN_MS, easing = FastOutSlowInEasing))
            } finally {
                moving = false
            }
        }
    }

    fun closeTop() {
        if (stackNames.last() == Screen.SETUP.name) {
            Setup.close(context)
            saved.removeState(Screen.SETUP.name) // The next look at it starts with the overview.
        }
        stackNames = stackNames.dropLast(1)
        searchTarget = null
    }

    fun back() {
        if (moving || stackNames.size <= 1) return
        moving = true
        side = 1f
        scope.launch {
            slide.animateTo(1f, tween(SLIDE_OUT_MS, easing = FastOutSlowInEasing))
            closeTop()
            slide.snapTo(0f)
            moving = false
        }
    }

    // Swipe back: the screen follows your finger, showing the one you're going back to.
    // (Plain back presses come through here too, without a swipe.)
    PredictiveBackHandler(enabled = stack.size > 1) { events ->
        moving = true
        try {
            events.collect { e ->
                side = if (e.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                slide.snapTo(e.progress * 0.85f)
            }
            slide.animateTo(1f, tween(SLIDE_OUT_MS, easing = FastOutSlowInEasing))
            closeTop()
            slide.snapTo(0f)
        } catch (e: CancellationException) {
            withContext(NonCancellable) { slide.animateTo(0f, tween(SLIDE_OUT_MS)) }
            throw e
        } finally {
            moving = false
        }
    }

    /** Goes straight to a screen, or to the setting [target] on it. A setup you haven't finished stays below it. */
    fun jump(screen: Screen, target: String? = null) {
        stackNames = stackNames.takeWhile { it == Screen.HOME.name || it == Screen.SETUP.name } + screen.name
        searchTarget = target
    }

    val request = openRequest.value
    LaunchedEffect(request) {
        when (request) {
            null -> return@LaunchedEffect
            MainActivity.OPEN_TYPING -> jump(Screen.TYPING)
            MainActivity.OPEN_GEMMA -> jump(Screen.TYPING, GEMMA)
            MainActivity.OPEN_OPENAI -> jump(Screen.AI_MODELS)
            MainActivity.OPEN_VOICE -> jump(Screen.VOICE)
            MainActivity.OPEN_ABOUT -> jump(Screen.ABOUT)
            MainActivity.OPEN_UPDATES, MainActivity.OPEN_DOWNLOAD -> {
                jump(Screen.ABOUT, "Updates")
                updateRequest = request
            }
        }
        openRequest.value = null
    }

    @Composable
    fun ScreenContent(screen: Screen) {
        when (screen) {
            Screen.HOME -> HomeScreen(
                settings, onOpen = { open(it) }, onSearchPick = { open(it.screen, it.target) },
                onGemma = { open(Screen.TYPING, GEMMA) },
            )
            Screen.SETUP -> SetupScreen(onOpen = { open(it) }, onClose = ::back)
            Screen.THEMES -> ThemesScreen(settings, onBack = ::back, onCustomize = { open(Screen.CUSTOMIZE) })
            Screen.CUSTOMIZE -> CustomizeScreen(settings, onBack = ::back)
            Screen.LAYOUT -> LayoutScreen(settings, onBack = ::back, onToolbar = { open(Screen.TOOLBAR) })
            Screen.TOOLBAR -> ToolbarScreen(settings, onBack = ::back)
            Screen.TYPING -> TypingScreen(settings, onBack = ::back, onTrail = { open(Screen.SWIPE_TRAIL) })
            Screen.SWIPE_TRAIL -> SwipeTrailScreen(settings, onBack = ::back)
            Screen.TYPING_DIAGNOSTICS -> TypingDiagnosticsScreen(onBack = ::back)
            Screen.WORDS -> WordsScreen(
                settings, onBack = ::back,
                onMyWords = { open(Screen.MY_WORDS) },
                onShortcuts = { open(Screen.SHORTCUTS) },
                onLearnedWords = { open(Screen.LEARNED_WORDS) },
            )
            Screen.SHORTCUTS -> ShortcutsScreen(settings, onBack = ::back)
            Screen.MY_WORDS -> MyWordsScreen(settings, onBack = ::back)
            Screen.LEARNED_WORDS -> LearnedWordsScreen(settings.activeLanguage, onBack = ::back)
            Screen.SOUND -> SoundScreen(settings, onBack = ::back)
            Screen.LANGUAGES -> LanguagesScreen(settings, onBack = ::back)
            Screen.VOICE -> VoiceScreen(settings, onKey = { open(Screen.AI_MODELS) }, onBack = ::back)
            Screen.AI_MODELS -> AiModelsScreen(settings, onUsage = { open(Screen.AI_USAGE) }, onBack = ::back)
            Screen.AI_USAGE -> AiUsageScreen(onBack = ::back)
            Screen.BACKUP -> BackupScreen(onBack = ::back)
            Screen.ABOUT -> AboutScreen(
                onBack = ::back, onDiagnostics = { open(Screen.TYPING_DIAGNOSTICS) },
                updateRequest = updateRequest,
                onUpdateRequestHandled = { updateRequest = null },
            )
        }
    }

    val background = MaterialTheme.colorScheme.background
    BoxWithConstraints(Modifier.fillMaxSize().background(background)) {
        val width = constraints.maxWidth.toFloat()
        val v = slide.value
        // One loop for both: a screen keeps its state only if it stays in the same place of the code when it moves below.
        listOfNotNull(below.takeIf { v > 0f }, top).forEach { screen ->
            key(screen) {
                val onTop = screen == top
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // The screen underneath, while the top one slides: it drifts in a little and brightens.
                            translationX = if (onTop) v * width * side else -(1f - v) * width * 0.25f * side
                            if (onTop && v > 0f) {
                                val sc = 1f - 0.06f * v
                                scaleX = sc
                                scaleY = sc
                                shadowElevation = 18.dp.toPx()
                                shape = RoundedCornerShape(28.dp)
                                clip = true
                            }
                        }
                        .drawWithContent {
                            drawContent()
                            if (!onTop) drawRect(Color.Black, alpha = 0.22f * (1f - v))
                        }
                        .background(background)
                ) {
                    CompositionLocalProvider(LocalSearchTarget provides searchTarget.takeIf { onTop }) {
                        saved.SaveableStateProvider(screen.name) { ScreenContent(screen) }
                    }
                }
            }
        }
    }
}

private const val SLIDE_IN_MS = 340
private const val SLIDE_OUT_MS = 260
