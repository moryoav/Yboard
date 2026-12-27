package com.yboard.keyboard.backup

import com.yboard.keyboard.settings.YboardSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** What a backup holds. The clipboard history, AI usage, the typing log, Gemma and sticker packs are left out on purpose. */
internal class Backup(
    /** Names a background photo by its key in [photos], not by its path on the phone. */
    val settings: YboardSettings,
    val photos: Map<String, ByteArray> = emptyMap(),
    val recentEmoji: List<String> = emptyList(),
    val openAiKey: String? = null,
    /** What Yboard learned, as the phone stores it: words and what follows them by language, the finger map by grip. */
    val words: Map<String, String> = emptyMap(),
    val nextWords: Map<String, String> = emptyMap(),
    val fingerMaps: Map<String, String> = emptyMap(),
    /** The phone model, because the finger map only fits the phone it was learned on. */
    val phone: String = "",
    /** The files of the stickers you made. Empty in backups from before 1.40.0. */
    val stickers: Map<String, ByteArray> = emptyMap(),
) {
    fun pack(): ByteArray {
        val content = JSONObject()
            .put("settings", settings.toJson()).put("recentEmoji", JSONArray(recentEmoji)).putOpt("openAiKey", openAiKey)
            .put("words", JSONObject(words)).put("nextWords", JSONObject(nextWords))
            .put("fingerMaps", JSONObject(fingerMaps)).put("phone", phone)
        val packed = ByteArrayOutputStream()
        ZipOutputStream(packed).use { zip ->
            zip.putNextEntry(ZipEntry(CONTENT))
            zip.write(content.toString().toByteArray())
            for ((folder, files) in listOf(PHOTOS to photos, STICKERS to stickers)) files.forEach { (name, file) ->
                zip.putNextEntry(ZipEntry(folder + name))
                zip.write(file)
            }
        }
        return packed.toByteArray()
    }

    companion object {
        private const val CONTENT = "backup.json"
        private const val PHOTOS = "photos/"
        private const val STICKERS = "stickers/"

        fun unpack(packed: ByteArray): Backup {
            val files = LinkedHashMap<String, ByteArray>()
            ZipInputStream(packed.inputStream()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    files[entry.name] = zip.readBytes()
                }
            }
            val content = JSONObject(checkNotNull(files.remove(CONTENT)).decodeToString())
            fun filesIn(folder: String) = files.filterKeys { it.startsWith(folder) }.mapKeys { it.key.removePrefix(folder) }
            fun strings(name: String) = content.getJSONObject(name).let { o -> o.keys().asSequence().associateWith(o::getString) }
            val emoji = content.getJSONArray("recentEmoji")
            return Backup(
                settings = YboardSettings.fromJson(content.getString("settings")),
                photos = filesIn(PHOTOS),
                recentEmoji = List(emoji.length(), emoji::getString),
                openAiKey = if (content.has("openAiKey")) content.getString("openAiKey") else null,
                words = strings("words"), nextWords = strings("nextWords"), fingerMaps = strings("fingerMaps"),
                phone = content.getString("phone"),
                stickers = filesIn(STICKERS),
            )
        }
    }
}

/** A file that can't be restored, with the reason for the person who picked it. */
internal class UnusableBackup(message: String) : Exception(message)

/**
 * A backup as it is stored in a .yboard file, encrypted with a password. Without the password only the date can be read.
 * The file holds [SIGNATURE], [FORMAT], the date, PBKDF2 rounds, salt, IV, the AES-GCM content and a CRC-32 of all that.
 */
internal class BackupFile private constructor(val bytes: ByteArray) {
    private val header = bytes.copyOf(HEADER_SIZE)

    /** When it was saved, in milliseconds since 1970. */
    val created: Long get() = ByteBuffer.wrap(header).getLong(SIGNATURE.size + 1)

    /** Null when the password is wrong. Slow on purpose, so that nobody can try many passwords. */
    fun open(password: String): Backup? {
        val packed = try {
            cipher(Cipher.DECRYPT_MODE, header, password).doFinal(bytes, HEADER_SIZE, bytes.size - HEADER_SIZE - CHECKSUM_SIZE)
        } catch (_: BadPaddingException) {
            return null
        }
        return Backup.unpack(packed)
    }

    companion object {
        const val MIN_PASSWORD = 8
        private val SIGNATURE = "YBOARD\u0000".toByteArray()
        private const val FORMAT: Byte = 1
        private const val ROUNDS = 600_000
        private const val SALT_SIZE = 16
        private const val IV_SIZE = 12
        private val HEADER_SIZE = SIGNATURE.size + 1 + Long.SIZE_BYTES + Int.SIZE_BYTES + SALT_SIZE + IV_SIZE
        private const val CHECKSUM_SIZE = Int.SIZE_BYTES

        fun lock(backup: Backup, password: String, created: Long = System.currentTimeMillis()): BackupFile {
            val random = ByteArray(SALT_SIZE + IV_SIZE).also(SecureRandom()::nextBytes)
            val header = ByteBuffer.allocate(HEADER_SIZE)
                .put(SIGNATURE).put(FORMAT).putLong(created).putInt(ROUNDS).put(random).array()
            val locked = header + cipher(Cipher.ENCRYPT_MODE, header, password).doFinal(backup.pack())
            return BackupFile(locked + ByteBuffer.allocate(CHECKSUM_SIZE).putInt(checksum(locked, locked.size)).array())
        }

        /** Tells a damaged file apart from a wrong password, and looks at a wrong file no further than its first bytes. */
        fun read(input: InputStream): BackupFile {
            val start = ByteArray(SIGNATURE.size)
            try { DataInputStream(input).readFully(start) } catch (_: EOFException) {}
            if (!start.contentEquals(SIGNATURE)) throw UnusableBackup("This isn't a Yboard backup.")
            val bytes = start + input.readBytes()
            if (bytes.size > SIGNATURE.size && bytes[SIGNATURE.size] > FORMAT)
                throw UnusableBackup("This backup is from a newer Yboard. Update Yboard first.")
            val end = bytes.size - CHECKSUM_SIZE
            if (end <= HEADER_SIZE || ByteBuffer.wrap(bytes).getInt(end) != checksum(bytes, end))
                throw UnusableBackup("This backup is damaged or incomplete.")
            return BackupFile(bytes)
        }

        private fun checksum(bytes: ByteArray, size: Int) = CRC32().apply { update(bytes, 0, size) }.value.toInt()

        private fun cipher(mode: Int, header: ByteArray, password: String): Cipher {
            val fields = ByteBuffer.wrap(header, SIGNATURE.size + 1 + Long.SIZE_BYTES, Int.SIZE_BYTES + SALT_SIZE + IV_SIZE)
            val rounds = fields.getInt()
            val salt = ByteArray(SALT_SIZE).also { fields.get(it) }
            val iv = ByteArray(IV_SIZE).also { fields.get(it) }
            val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec(password.toCharArray(), salt, rounds, 256)).encoded
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
                updateAAD(header)
            }
        }
    }
}
