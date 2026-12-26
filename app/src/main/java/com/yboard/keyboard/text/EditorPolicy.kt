package com.yboard.keyboard.text

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** App flags are hints, not a switch for the user's glide-typing preference. */
object EditorPolicy {
    fun glide(inputType: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return inputType and InputType.TYPE_MASK_VARIATION !in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )
    }

    fun url(inputType: Int): Boolean =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            inputType and InputType.TYPE_MASK_VARIATION == InputType.TYPE_TEXT_VARIATION_URI

    fun suggestions(inputType: Int): Boolean = glide(inputType) && !url(inputType) &&
        inputType and InputType.TYPE_MASK_VARIATION !in setOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )

    fun personalized(inputType: Int, imeOptions: Int): Boolean = suggestions(inputType) &&
        imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0

    /**
     * Keep the keyboard tools in message and free-form multiline editors. The exception: a suggestion is [offered] for a
     * multiline box, because the keyboard shows them for the form it's in. Android doesn't show it anywhere else then.
     */
    fun inlineAutofill(inputType: Int, imeOptions: Int, offered: Boolean = false): Boolean {
        if (!suggestions(inputType)) return true
        if (imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE -> false
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ->
                offered || inputType and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) == 0
            else -> true
        }
    }
}
