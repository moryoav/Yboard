package com.yboard.keyboard.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.yboard.keyboard.R
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.UserWords

/** Your own words in one place: the ones you added, your shortcuts, and the ones Yboard learned. */
@Composable
fun WordsScreen(
    settings: YboardSettings,
    onBack: () -> Unit,
    onMyWords: () -> Unit,
    onShortcuts: () -> Unit,
    onLearnedWords: () -> Unit,
) {
    val context = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    ScreenScaffold(Screen.WORDS.title, onBack) {
        Section {
            NavRow(R.drawable.ic_book, Screen.MY_WORDS.title, myWordsSummary(settings), onMyWords)
            RowDivider()
            NavRow(R.drawable.ic_text_fields, Screen.SHORTCUTS.title, "\"omw\" becomes \"On my way!\" — make your own", onShortcuts)
        }
        Section(Screen.LEARNED_WORDS.title) {
            SwitchRow(
                "Learn my words", "Remember your words, what usually follows them and how you swipe (stays on this phone)",
                settings.learnWords, enabled = settings.suggestions,
            ) { b -> Prefs.update { it.copy(learnWords = b) } }
            if (!settings.suggestions) HintText("Needs Word suggestions, which are off in Typing.")
            NavRow(R.drawable.ic_keyboard, VIEW_LEARNED_WORDS, "Review and remove words in English and Hebrew", onLearnedWords)
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                OutlinedButton(onClick = { confirmClear = true }) {
                    Icon(painterResource(R.drawable.ic_delete), null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Text("Clear learned words")
                }
            }
            HintText("Hold a suggestion to make Yboard forget a word it learned.")
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear learned words?") },
            text = { Text("Yboard will forget the words it learned from your typing, what usually follows them and how you swipe, in English and Hebrew. The built-in dictionary stays.") },
            confirmButton = {
                TextButton(onClick = {
                    UserWords.clearAll(context)
                    confirmClear = false
                    Toast.makeText(context, "Learned words cleared", Toast.LENGTH_SHORT).show()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
