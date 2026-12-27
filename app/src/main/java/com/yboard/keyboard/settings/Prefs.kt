package com.yboard.keyboard.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Single source of truth for settings. The keyboard service and the settings app run
 * in the same process, so changes made in the app show up on the keyboard instantly.
 */
object Prefs {
    private const val FILE = "yboard"
    /** The clipboard history has its own file, which Android's backup leaves out: copied text is often private. */
    internal const val CLIPS_FILE = "yboard_clips"
    private const val KEY_SETTINGS = "settings"
    private const val KEY_CLIPS = "clips"
    private const val KEY_PASTED_CLIP_TIMESTAMP = "pasted_clip_timestamp"
    private const val KEY_RECENT_EMOJI = "recent_emoji"
    private const val KEY_RECENT_STICKERS = "recent_stickers"
    private const val KEY_HIDDEN_STICKERS = "hidden_stickers"
    private const val KEY_WHATSAPP_FOLDER = "whatsapp_folder"
    private const val MAX_RECENT_EMOJI = 32
    private const val MAX_RECENT_STICKERS = 30

    private var sp: SharedPreferences? = null
    private var clipsFile: SharedPreferences? = null
    private val _state = MutableStateFlow(YboardSettings())
    val state: StateFlow<YboardSettings> get() = _state
    val current: YboardSettings get() = _state.value

    private val listeners = CopyOnWriteArraySet<(YboardSettings) -> Unit>()

    fun init(context: Context) {
        if (sp != null) return
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val copied = context.applicationContext.getSharedPreferences(CLIPS_FILE, Context.MODE_PRIVATE)
        // Up to 1.36.0 the clipboard history was in the settings file. It goes from there only once it is saved.
        prefs.getString(KEY_CLIPS, null)?.let { old ->
            if (copied.edit().putString(KEY_CLIPS, old).commit()) prefs.edit { remove(KEY_CLIPS) }
        }
        // Up to 1.36.1 your email address was in the settings.
        prefs.getString(KEY_SETTINGS, null)?.takeIf { "\"myEmail\"" in it }?.let { old ->
            runCatching { JSONObject(old).apply { remove("myEmail") }.toString() }
                .onSuccess { prefs.edit { putString(KEY_SETTINGS, it) } }
        }
        sp = prefs
        clipsFile = copied
        _state.value = YboardSettings.fromJson(prefs.getString(KEY_SETTINGS, null))
    }

    fun update(transform: (YboardSettings) -> YboardSettings) {
        val next = transform(_state.value)
        if (next == _state.value) return
        _state.value = next
        sp?.edit()?.putString(KEY_SETTINGS, next.toJson())?.apply()
        listeners.forEach { it(next) }
    }

    fun updateTheme(transform: (KeyboardTheme) -> KeyboardTheme) =
        update { s -> s.copy(theme = transform(s.theme)) }

    fun addListener(l: (YboardSettings) -> Unit) { listeners.add(l) }
    fun removeListener(l: (YboardSettings) -> Unit) { listeners.remove(l) }

    // ---- Clipboard history, recent emoji and stickers (small string lists) ----

    private fun loadList(file: SharedPreferences?, key: String): MutableList<String> {
        val raw = file?.getString(key, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { arr.getString(it) }
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    private fun saveList(file: SharedPreferences?, key: String, list: List<String>) {
        file?.edit()?.putString(key, JSONArray(list).toString())?.apply()
    }

    fun clips() = loadList(clipsFile, KEY_CLIPS)
    fun saveClips(list: List<String>) = saveList(clipsFile, KEY_CLIPS, list)
    var pastedClipTimestamp: Long
        get() = sp?.getLong(KEY_PASTED_CLIP_TIMESTAMP, 0L) ?: 0L
        set(value) { sp?.edit()?.putLong(KEY_PASTED_CLIP_TIMESTAMP, value)?.apply() }

    fun recentEmoji() = loadList(sp, KEY_RECENT_EMOJI)
    fun saveRecentEmoji(list: List<String>) = saveList(sp, KEY_RECENT_EMOJI, list)
    fun addRecentEmoji(emoji: String) = saveRecentEmoji((listOf(emoji) + recentEmoji()).distinct().take(MAX_RECENT_EMOJI))

    /** The paths of the stickers you sent lately. */
    fun recentStickers() = loadList(sp, KEY_RECENT_STICKERS)
    fun addRecentSticker(path: String) =
        saveList(sp, KEY_RECENT_STICKERS, (listOf(path) + recentStickers()).distinct().take(MAX_RECENT_STICKERS))

    /** The names of the WhatsApp stickers you don't want to see. */
    fun hiddenStickers() = loadList(sp, KEY_HIDDEN_STICKERS)
    fun hideSticker(name: String) = saveList(sp, KEY_HIDDEN_STICKERS, (hiddenStickers() + name).distinct())
    /** The folder of WhatsApp's stickers, once you chose it. */
    var whatsAppFolder: String?
        get() = sp?.getString(KEY_WHATSAPP_FOLDER, null)
        set(value) { sp?.edit()?.putString(KEY_WHATSAPP_FOLDER, value)?.apply() }
}

/** Every text in this file, by its name. */
internal fun SharedPreferences.texts(): Map<String, String> =
    buildMap { all.forEach { (name, value) -> if (value is String) put(name, value) } }

/** Makes [texts] the only content of this file. */
internal fun SharedPreferences.replaceTexts(texts: Map<String, String>) = edit {
    clear()
    texts.forEach { (name, text) -> putString(name, text) }
}
