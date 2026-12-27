package com.yboard.keyboard

import android.app.Instrumentation
import android.net.Uri
import android.os.SystemClock
import com.yboard.keyboard.backup.Backup
import com.yboard.keyboard.backup.PhoneBackup
import com.yboard.keyboard.settings.BgType
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ThemePresets
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.stickers.StickerStore
import com.yboard.keyboard.text.FingerMap
import com.yboard.keyboard.text.Pt
import com.yboard.keyboard.text.UserWords
import com.yboard.keyboard.voice.ApiKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.random.Random

/** Saves synthetic data, changes all of it, and restores it under the objects a running keyboard would still hold. */
internal class BackupChecks(private val instrumentation: Instrumentation) {
    private val context = instrumentation.targetContext
    private val grip = "en OFF upright"
    private val keys = "helo".associateWith { Pt("qwertyuiopasdfghjkl".indexOf(it) % 10 * 100f, if (it in "eo") 0f else 100f) }

    fun run(): String = runBlocking(Dispatchers.Main) {
        Prefs.init(context)
        val original = Prefs.current
        check(ApiKeyStore.get(context) == null) { "Use a dedicated emulator without an API key" }
        try {
            roundTrip()
        } finally {
            Prefs.update { original }
            UserWords.clearAll(context)
            ApiKeyStore.clear(context)
            photos().forEach { it.delete() }
            delay(1000) // The process ends right after this, and settings are written in the background.
        }
    }

    private suspend fun roundTrip(): String {
        val english = UserWords.get(context, "en")
        val hebrew = UserWords.get(context, "he")
        val fingers = FingerMap.get(context, grip)
        UserWords.clearAll(context)
        repeat(3) { english.learn("Zorblax", before = "my ") }
        hebrew.learn("שקשוקה", 2)
        fingers.learn("hello", listOf(keys.getValue('h'), keys.getValue('e'), keys.getValue('l'), keys.getValue('o')), keys, 100f)
        val photo = File(context.filesDir, "bg_1.jpg").apply { writeBytes(Random(1).nextBytes(12_000_000)) }
        val theme = ThemePresets.ocean.copy(name = "Beach", bgType = BgType.IMAGE, bgImagePath = photo.absolutePath)
        val settings = YboardSettings(theme = theme, savedThemes = listOf(theme, ThemePresets.aurora), myWords = listOf("Quibble"))
        Prefs.update { settings }
        Prefs.saveRecentEmoji(listOf("🦔", "🍕"))
        ApiKeyStore.set(context, KEY)
        val sticker = StickerStore.keep(context, Random(2).nextBytes(60_000), "Zorblax on a beach")
        val picture = checkNotNull(StickerStore.read(context, sticker))
        val words = UserWords.export(context)
        val fingerMaps = FingerMap.export(context)
        val content = photo.readBytes()
        check(words.first.keys == setOf("en", "he") && fingerMaps.keys == setOf(grip))

        // Saving. The file is encrypted before anyone chooses a place, and nothing of it stays behind.
        val file = File(context.cacheDir, "check.yboard").apply { writeText("an older backup") }
        var started = SystemClock.elapsedRealtime()
        PhoneBackup.prepare(context, PASSWORD)
        val saveTime = SystemClock.elapsedRealtime() - started
        check(PhoneBackup.save(context, Uri.fromFile(file)))
        check(context.cacheDir.list().orEmpty().none { it == "backup.yboard" })
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        check(listOf(KEY, "orblax", "Beach", "settings").none { it in raw })

        // A place that can't be written keeps what was there.
        val locked = File(context.cacheDir, "locked.yboard").apply { writeText("an older backup"); setReadOnly() }
        PhoneBackup.prepare(context, PASSWORD)
        check(!PhoneBackup.save(context, Uri.fromFile(locked)) && locked.readText() == "an older backup")
        locked.delete()

        // Everything is different now, and the old words are about to be saved.
        Prefs.update { YboardSettings(hebrew = false) }
        Prefs.saveRecentEmoji(listOf("🚗"))
        ApiKeyStore.set(context, "sk-another-key-for-this-check")
        StickerStore.remove(context, sticker)
        val newer = StickerStore.keep(context, Random(3).nextBytes(60_000), "Made since the backup")
        photo.delete()
        File(context.filesDir, "bg_2.jpg").writeText("no theme uses this one")
        UserWords.clearAll(context)
        val undo = checkNotNull(english.record("Wrongword", 5, "my "))
        fingers.learn("hole", listOf(keys.getValue('h'), keys.getValue('o'), keys.getValue('l'), keys.getValue('e')), keys, 100f)
        val changed = FingerMap.export(context)

        val picked = PhoneBackup.read(context, Uri.fromFile(file))
        check(picked.open("$PASSWORD ") == null)
        check(Prefs.recentEmoji() == listOf("🚗") && english.count("zorblax") == 0)
        started = SystemClock.elapsedRealtime()
        val backup = checkNotNull(picked.open(PASSWORD))
        val openTime = SystemClock.elapsedRealtime() - started

        // From another phone model: the finger map of this phone stays.
        PhoneBackup.restore(context, backup.on("Another phone"))
        check(FingerMap.export(context) == changed)
        PhoneBackup.restore(context, backup)
        undo()
        delay(3500)
        check(english === UserWords.get(context, "en") && english.count("zorblax") == 3 && english.count("wrongword") == 0)
        check(english.next.after("my ")?.counts == mapOf("zorblax" to 3))
        check(hebrew.count("שקשוקה") == 2)
        check(UserWords.export(context) == words)
        check(FingerMap.export(context) == fingerMaps && fingers.snapshot() == fingerMaps[grip])
        check(Prefs.recentEmoji() == listOf("🦔", "🍕") && ApiKeyStore.get(context) == KEY)
        val restored = photos().single()
        check(restored != photo && restored.readBytes().contentEquals(content))
        val expected = theme.copy(bgImagePath = restored.absolutePath)
        check(Prefs.current == settings.copy(theme = expected, savedThemes = listOf(expected, ThemePresets.aurora)))

        // Stickers come back with their text, and the ones made since stay.
        val stickers = StickerStore.mine(context)
        check(stickers.map { it.path to it.text } == listOf(newer, sticker).map { it.path to it.text })
        check(StickerStore.read(context, stickers[1]).contentEquals(picture))
        stickers.forEach { StickerStore.remove(context, it) }

        // A backup without a key leaves the key on the phone alone.
        PhoneBackup.restore(context, Backup(settings.copy(theme = ThemePresets.aurora, savedThemes = emptyList())))
        check(ApiKeyStore.get(context) == KEY && photos().isEmpty() && english.count("zorblax") == 0)
        file.delete()
        return "Backup and restore passed. Making it took $saveTime ms, opening it $openTime ms, size ${raw.length} bytes"
    }

    private fun Backup.on(phone: String) =
        Backup(settings, photos, recentEmoji, openAiKey, words, nextWords, fingerMaps, phone, stickers)

    private fun photos() = context.filesDir.listFiles { file -> file.name.startsWith("bg_") }.orEmpty().toList()

    private companion object {
        const val PASSWORD = "correct horse סוס"
        const val KEY = "sk-test-not-a-real-key-0123456789"
    }
}
