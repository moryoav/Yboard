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

    private fun isText(inputType: Int, vararg variations: Int): Boolean =
        inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
            inputType and InputType.TYPE_MASK_VARIATION in variations

    /** An email box on a web page. It takes nothing but an address, unlike To in a mail app, where you also look for names. */
    fun webEmail(inputType: Int): Boolean = isText(inputType, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)

    fun email(inputType: Int): Boolean = webEmail(inputType) || isText(inputType, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)

    /**
     * The view with [fieldId] is one text box of the app. Others can hold many, such as a web page, and Android doesn't
     * say when you go from one of those to the next. Browsers don't pass on a [hint].
     */
    fun ownView(fieldId: Int, inputType: Int, hint: CharSequence?): Boolean =
        fieldId > 0xFFFFFF && // from the app's layout
            !hint.isNullOrBlank() && !isText(inputType, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)

    /** Email and web addresses: you can swipe here, but nothing is predicted or learned. */
    fun address(inputType: Int): Boolean = email(inputType) || isText(inputType, InputType.TYPE_TEXT_VARIATION_URI)

    fun suggestions(inputType: Int): Boolean = glide(inputType) && !address(inputType)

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
