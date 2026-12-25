package com.yboard.keyboard.voice

import android.content.Context
import com.yboard.keyboard.settings.SecretCipher

/**
 * The user's OpenAI API key. Encrypted with a key that lives in the phone's Android Keystore
 * (it can't be copied off the phone), kept out of Android's backups, and never logged.
 * A backup file you save yourself contains it, encrypted with your password.
 */
object ApiKeyStore {
    private const val FILE = "yboard_secret"
    private const val PREF = "openai_key"
    private val cipher = SecretCipher("yboard_api_key")

    @Volatile private var cached: String? = null

    fun get(context: Context): String? {
        cached?.let { return it }
        val blob = prefs(context).getString(PREF, null) ?: return null
        return try {
            cipher.decrypt(blob).also { cached = it }
        } catch (e: Exception) {
            null  // e.g. restored on another phone: the Keystore key isn't there
        }
    }

    fun set(context: Context, key: String) {
        prefs(context).edit().putString(PREF, cipher.encrypt(key)).apply()
        cached = key
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(PREF).apply()
        cached = null
    }

    /** Cleans up a pasted key: spaces, line breaks and quotes around it. */
    fun clean(raw: String): String = raw.trim().trim('"', '\'', '`').filterNot { it.isWhitespace() }

    /** "sk-pr…a1b2": enough to recognize the key, not enough to use it. */
    fun masked(key: String): String = if (key.length <= 12) "••••" else key.take(5) + "…" + key.takeLast(4)

    /** Text that looks like an API key or token (used to keep keys out of clipboard history). */
    fun looksLikeSecret(text: String): Boolean {
        val t = text.trim()
        if (t.length < 24 || t.any { it.isWhitespace() }) return false
        if (t.startsWith("sk-") || t.startsWith("sk_") || t.startsWith("AIza") || t.startsWith("gsk_")) return true
        // Long random-looking tokens: letters and digits mixed, no spaces.
        return t.length >= 32 && t.all { it.isLetterOrDigit() || it == '-' || it == '_' } &&
            t.any { it.isDigit() } && t.any { it.isUpperCase() } && t.any { it.isLowerCase() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
