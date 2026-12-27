package com.yboard.keyboard

import com.yboard.keyboard.backup.Backup
import com.yboard.keyboard.backup.BackupFile
import com.yboard.keyboard.backup.UnusableBackup
import com.yboard.keyboard.settings.BgType
import com.yboard.keyboard.settings.Prefs
import com.yboard.keyboard.settings.ThemePresets
import com.yboard.keyboard.settings.YboardSettings
import com.yboard.keyboard.text.NextWords
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.random.Random

class BackupTest {
    private val photoTheme = ThemePresets.ocean.copy(name = "Beach", bgType = BgType.IMAGE, bgImagePath = "bg_1.jpg")
    private val backup = Backup(
        settings = YboardSettings(
            theme = photoTheme, savedThemes = listOf(photoTheme, ThemePresets.aurora), heightScale = 1.2f, hebrew = false,
            myWords = listOf("Zorblax", "שקשוקה"), shortcuts = listOf("brb" to "Be right back!"),
        ),
        photos = mapOf("bg_1.jpg" to Random(1).nextBytes(100_000)),
        recentEmoji = listOf("🦔", "🍕"),
        openAiKey = "sk-test-not-a-real-key",
        words = mapOf("en" to """{"zorblax":["Zorblax",3]}""", "he" to """{"שקשוקה":["שקשוקה",2]}"""),
        nextWords = mapOf("en" to "my 3 zorblax 3"),
        fingerMaps = mapOf("en OFF upright" to "l 5.0 -0.4 0.1"),
        phone = "Test phone",
        stickers = mapOf("1798200000000-0123abcd.webp" to Random(3).nextBytes(50_000), "1798200000000-0123abcd.txt" to "יום הולדת".toByteArray()),
    )

    @Test fun everythingComesBack() {
        val file = reopen(locked.bytes)
        assertEquals(DATE, file.created)
        assertSame(checkNotNull(file.open(PASSWORD)))
    }

    @Test fun aPhoneWithNothingToSaveWorksToo() {
        val opened = checkNotNull(Backup.unpack(Backup(YboardSettings()).pack()))
        assertEquals(YboardSettings(), opened.settings)
        assertNull(opened.openAiKey)
        assertTrue(opened.photos.isEmpty() && opened.words.isEmpty() && opened.recentEmoji.isEmpty() && opened.stickers.isEmpty())
    }

    @Test fun onlyTheRightPasswordOpensIt() {
        assertNull(locked.open(PASSWORD.uppercase()))
        assertNull(locked.open(PASSWORD.replace('ס', 'ש')))
    }

    @Test fun nothingCanBeReadWithoutThePassword() {
        val text = locked.bytes.toString(Charsets.ISO_8859_1)
        for (secret in listOf("sk-test", "orblax", "settings", "backup.json", "bg_1", "0123abcd"))
            assertFalse(secret, secret in text)
        // The same content never looks the same twice.
        val again = BackupFile.lock(backup, PASSWORD, DATE).bytes
        assertFalse(again.takeLast(1000) == locked.bytes.takeLast(1000))
    }

    @Test fun aDamagedFileIsNotCalledAWrongPassword() {
        val bytes = locked.bytes
        for (size in listOf(8, 40, bytes.size / 2, bytes.size - 1)) assertUnusable("damaged", bytes.copyOf(size))
        for (at in listOf(10, 30, 60, bytes.size / 2, bytes.size - 1))
            assertUnusable("damaged", bytes.clone().also { it[at] = (it[at] + 1).toByte() })
    }

    @Test fun aChangedDateIsNoticed() {
        val bytes = locked.bytes.clone()
        bytes[15]++
        val end = bytes.size - 4
        ByteBuffer.wrap(bytes).putInt(end, CRC32().apply { update(bytes, 0, end) }.value.toInt())
        assertNull(reopen(bytes).open(PASSWORD))
    }

    @Test fun otherFilesAreRefused() {
        val photo = byteArrayOf(-1, -40, -1, -32) + Random(2).nextBytes(5000)
        for (bytes in listOf(ByteArray(0), "YB".toByteArray(), "Yboard backup".toByteArray(), photo, backup.pack()))
            assertUnusable("isn't a Yboard backup", bytes)
    }

    @Test fun aNewerFormatAsksForAnUpdate() =
        assertUnusable("Update Yboard", locked.bytes.clone().also { it[7]++ })

    /** Saved by version 1.33.0. Every later version has to open it. */
    @Test fun aBackupFromTheFirstVersionStillOpens() {
        val file = BackupFile.read(checkNotNull(javaClass.getResourceAsStream("/backup-1.33.0.yboard")))
        assertEquals(DATE, file.created)
        val opened = checkNotNull(file.open(PASSWORD))
        assertEquals("Beach", opened.settings.theme.name)
        assertEquals(listOf("Zorblax", "שקשוקה"), opened.settings.myWords)
        assertEquals("sk-test-not-a-real-key", opened.openAiKey)
        assertEquals(backup.words, opened.words)
        assertEquals("a photo", opened.photos.getValue("bg_1.jpg").decodeToString())
        assertTrue(opened.stickers.isEmpty())
    }

    @Test fun whatFollowsAWordIsReplacedInPlace() {
        val next = NextWords("my 3 dog 3")
        next.load("my 2 zorblax 2")
        assertEquals(mapOf("zorblax" to 2), next.after("my ")?.counts)
        next.load(null)
        assertNull(next.after("my "))
    }

    private fun reopen(bytes: ByteArray) = BackupFile.read(bytes.inputStream())

    private fun assertUnusable(reason: String, bytes: ByteArray) {
        val problem = assertThrows(UnusableBackup::class.java) { reopen(bytes) }
        assertTrue(problem.message, reason in problem.message.orEmpty())
    }

    @Test fun androidsOwnBackupLeavesOutWhatIsPrivate() {
        fun leftOut(file: String, section: String) = Regex("path=\"(\\w+)(\\.xml)?\"").findAll(
            File("src/main/res/xml/$file.xml").readText().substringAfter("<$section>").substringBefore("</$section>")
        ).map { it.groupValues[1] }.toSet()
        val private = setOf("yboard_secret", Prefs.CLIPS_FILE, "yboard_finger", "yboard_typing_diagnostics")
        val learned = setOf("yboard_words", "yboard_next")
        val large = setOf("stickers")
        assertEquals(private + learned + large, leftOut("backup_rules", "full-backup-content"))
        assertEquals(private + learned + large, leftOut("data_extraction_rules", "cloud-backup"))
        assertEquals(private, leftOut("data_extraction_rules", "device-transfer"))
    }

    private fun assertSame(other: Backup) {
        assertEquals(backup.settings, other.settings)
        assertEquals(backup.photos.keys, other.photos.keys)
        backup.photos.forEach { (name, photo) -> assertArrayEquals(photo, other.photos[name]) }
        assertEquals(backup.stickers.keys, other.stickers.keys)
        backup.stickers.forEach { (name, file) -> assertArrayEquals(file, other.stickers[name]) }
        assertEquals(backup.recentEmoji, other.recentEmoji)
        assertEquals(backup.openAiKey, other.openAiKey)
        assertEquals(backup.words, other.words)
        assertEquals(backup.nextWords, other.nextWords)
        assertEquals(backup.fingerMaps, other.fingerMaps)
        assertEquals(backup.phone, other.phone)
    }

    private val locked get() = lockedOnce ?: BackupFile.lock(backup, PASSWORD, DATE).also { lockedOnce = it }

    private companion object {
        const val PASSWORD = "correct horse סוס"
        const val DATE = 1_798_200_000_000L
        /** Deriving the key is slow on purpose, so the tests share one file. */
        var lockedOnce: BackupFile? = null
    }
}
