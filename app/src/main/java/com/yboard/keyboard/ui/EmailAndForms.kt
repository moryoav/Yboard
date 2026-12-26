package com.yboard.keyboard.ui

import android.os.Build
import androidx.compose.runtime.Composable
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.YboardSettings

/** Typing → "Email & forms": the email keys, and suggestions for forms from the phone's autofill service. */
@Composable
fun EmailAndFormsSection(settings: YboardSettings) {
    Section("Email & forms") {
        SwitchRow(
            "Email helpers",
            "In email boxes: @ and .com keys, and endings like @gmail.com in the strip",
            settings.emailHelpers,
        ) { b -> Prefs.update { it.copy(emailHelpers = b) } }
        val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        SwitchRow(
            "Form filling",
            if (supported) "Saved names, addresses, cards, logins and codes from texts show in the strip, like in Gboard"
            else "Needs Android 11 or newer",
            settings.autofillChips, enabled = supported,
        ) { b -> Prefs.update { it.copy(autofillChips = b) } }
        if (supported && settings.autofillChips) {
            HintText(
                "These come from your phone's autofill service (like Google or your password manager). Yboard only shows " +
                    "them and never sees your passwords. If nothing shows up, search for “autofill” in Android's settings and " +
                    "choose a service there."
            )
        }
    }
}
