package com.yboard.keyboard.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.R
import com.yboard.keyboard.ui.theme.BrandBrush

internal val EaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val EaseInOut = CubicBezierEasing(0.77f, 0f, 0.175f, 1f)

/** The picture on top of a setup page. The moving ones show what to do. */
@Composable
internal fun SetupPicture(step: SetupStep, done: Boolean) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(208.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
            .clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val strength by animateFloatAsState(if (done) 0f else 1f, tween(200), label = "picture")
        Box(Modifier.graphicsLayer { alpha = strength }.widthIn(max = 340.dp).padding(horizontal = 24.dp)) {
            when (step) {
                SetupStep.KEYBOARD -> ListPicture("Yboard", choice = false, other = true)
                SetupStep.SWITCH -> ListPicture("Yboard", choice = true, other = true)
                SetupStep.GEMMA -> SwipePicture()
                SetupStep.MICROPHONE -> TalkPicture()
                SetupStep.NOTIFICATIONS -> NotificationPicture()
                SetupStep.UPDATES -> ListPicture("Allow from this source", choice = false, other = false)
            }
        }
        AnimatedVisibility(
            done,
            enter = fadeIn(tween(200)) + scaleIn(tween(250, easing = EaseOut), initialScale = 0.9f),
            exit = fadeOut(tween(120)),
        ) { DoneBadge() }
    }
}

@Composable
internal fun DoneBadge(size: Int = 72) {
    Box(
        Modifier.size(size.dp).background(MaterialTheme.colorScheme.primary, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_done), contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size((size * 0.55f).dp),
        )
    }
}

/** Runs from 0 to 1 again and again. With animations turned off in Android it stays at 1, the finished picture. */
@Composable
private fun rememberLoop(millis: Int): State<Float> = rememberInfiniteTransition(label = "picture").animateFloat(
    0f, 1f, infiniteRepeatable(tween(millis, easing = LinearEasing)), label = "picture",
)

private const val TAP = 0.32f

/** A small copy of a list in Android's settings. A finger taps the control you need. */
@Composable
private fun ListPicture(label: String, choice: Boolean, other: Boolean) {
    val time = rememberLoop(3_000)
    val on by remember { derivedStateOf { time.value > TAP } }
    PictureCard {
        Column(Modifier.padding(vertical = 8.dp)) {
            if (other) ListRow(null, choice, checked = !(choice && on))
            ListRow(label, choice, checked = on) { time.value }
        }
    }
}

@Composable
private fun ListRow(label: String?, choice: Boolean, checked: Boolean, tap: (() -> Float)? = null) {
    val gray = MaterialTheme.colorScheme.outlineVariant
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        if (label == null) {
            Box(Modifier.size(34.dp).background(gray, RoundedCornerShape(10.dp)))
            Spacer(Modifier.width(14.dp))
            Box(Modifier.size(width = 84.dp, height = 12.dp).background(gray, CircleShape))
            Spacer(Modifier.weight(1f))
        } else {
            if (label == "Yboard") {
                LogoBadge(34)
                Spacer(Modifier.width(14.dp))
            }
            Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Box(Modifier.widthIn(min = 44.dp), contentAlignment = Alignment.Center) {
            if (choice) RadioButton(checked, onClick = null) else Switch(checked, onCheckedChange = null)
            if (tap != null) Finger(tap)
        }
    }
}

/** Comes down on the control, then fades once the control has moved. */
@Composable
private fun Finger(time: () -> Float) {
    val color = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(44.dp)
            .graphicsLayer {
                val arrived = ((time() - 0.16f) / (TAP - 0.16f)).coerceIn(0f, 1f)
                val left = ((time() - TAP - 0.06f) / 0.1f).coerceIn(0f, 1f)
                alpha = 0.35f * arrived * (1f - left)
                scaleX = 1.3f - 0.3f * EaseOut.transform(arrived)
                scaleY = scaleX
            }
            .background(color, CircleShape)
    )
}

private val letterRows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f)
private const val SWIPE_START = 0.14f
private const val SWIPE_END = 0.56f

/** A finger swipes "hello" across a small keyboard, and the word shows up above it. */
@Composable
private fun SwipePicture() {
    val time = rememberLoop(3_600)
    val written by remember { derivedStateOf { time.value > SWIPE_END || time.value < 0.05f } }
    val wordStrength by animateFloatAsState(if (written) 1f else 0f, tween(180), label = "words")
    val measurer = rememberTextMeasurer(cacheSize = 32)
    val keys = MaterialTheme.colorScheme.surfaceContainer
    val letters = MaterialTheme.typography.labelMedium.copy(color = MaterialTheme.colorScheme.onSurface)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.graphicsLayer { alpha = wordStrength }) {
            listOf("help", "hello", "held").forEach { word ->
                val best = word == "hello"
                Text(
                    word, Modifier.weight(1f), textAlign = TextAlign.Center,
                    style = if (best) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                    color = if (best) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Canvas(Modifier.fillMaxWidth().height(120.dp)) {
            val key = Size(size.width / 10, size.height / 3)
            val gap = 1.5.dp.toPx()
            val centers = HashMap<Char, Offset>()
            letterRows.forEachIndexed { row, (line, shift) ->
                line.forEachIndexed { column, letter ->
                    val center = Offset((column + shift + 0.5f) * key.width, (row + 0.5f) * key.height)
                    centers[letter] = center
                    drawRoundRect(
                        keys, center - Offset(key.width / 2 - gap, key.height / 2 - gap),
                        Size(key.width - 2 * gap, key.height - 2 * gap), CornerRadius(5.dp.toPx()),
                    )
                }
            }
            val t = time.value
            val trail = PathMeasure().apply { setPath(smoothLine("helo".map(centers::getValue)), false) }
            // The last trail fades before the next swipe starts.
            val fading = t < SWIPE_START
            val end = if (fading) 1f else EaseInOut.transform(((t - SWIPE_START) / (SWIPE_END - SWIPE_START)).coerceAtMost(1f))
            val drawn = Path().also { trail.getSegment(0f, trail.length * end, it) }
            drawPath(
                drawn, BrandBrush, alpha = if (fading) (1f - t / 0.08f).coerceAtLeast(0f) else 1f,
                style = Stroke(5.dp.toPx(), cap = StrokeCap.Round),
            )
            if (!fading && end < 1f) drawCircle(BrandBrush, 9.dp.toPx(), trail.getPosition(trail.length * end))
            centers.forEach { (letter, center) ->
                val text = measurer.measure(letter.toString(), letters)
                drawText(text, topLeft = center - Offset(text.size.width / 2f, text.size.height / 2f))
            }
        }
    }
}

/** A line through all [points] with round turns, like a finger draws it. */
private fun smoothLine(points: List<Offset>) = Path().apply {
    moveTo(points[0].x, points[0].y)
    for (i in 0 until points.lastIndex) {
        val from = points[i]
        val to = points[i + 1]
        val leaving = (to - points[maxOf(i - 1, 0)]) / 6f
        val arriving = (points[minOf(i + 2, points.lastIndex)] - from) / 6f
        cubicTo(from.x + leaving.x, from.y + leaving.y, to.x - arriving.x, to.y - arriving.y, to.x, to.y)
    }
}

@Composable
private fun TalkPicture() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val levels = listOf(14, 30, 48, 26, 38)
        Wave(levels)
        Box(Modifier.size(84.dp).background(MaterialTheme.colorScheme.primary, CircleShape), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_mic), contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(42.dp),
            )
        }
        Wave(levels.reversed())
    }
}

@Composable
private fun Wave(levels: List<Int>) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        levels.forEach {
            Box(Modifier.size(width = 6.dp, height = it.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), CircleShape))
        }
    }
}

@Composable
private fun NotificationPicture() {
    PictureCard {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            LogoBadge(40)
            Spacer(Modifier.width(14.dp))
            Column {
                Text("Yboard 2.0 is available", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Tap to review the update.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun PictureCard(content: @Composable () -> Unit) {
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainer, content = content)
}
