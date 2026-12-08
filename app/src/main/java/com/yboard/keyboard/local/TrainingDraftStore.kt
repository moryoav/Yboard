package com.yboard.keyboard.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Base64
import java.io.File
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import org.json.JSONArray
import org.json.JSONObject

internal class TrainingDraftStore(context: Context, name: String = "training-drafts.sqlite3") :
    SQLiteOpenHelper(context, File(context.noBackupFilesDir, name).absolutePath, null, 1) {
    data class Batch(val id: String, val through: Long, val envelope: ByteArray)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE drafts(id INTEGER PRIMARY KEY AUTOINCREMENT, app TEXT NOT NULL, " +
            "text TEXT NOT NULL, UNIQUE(app,text))")
        db.execSQL("CREATE TABLE outbox(id TEXT PRIMARY KEY, through INTEGER NOT NULL, envelope BLOB NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun count(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM drafts", null).use {
        check(it.moveToFirst())
        it.getInt(0)
    }

    fun append(app: String, text: String) {
        writableDatabase.insertWithOnConflict("drafts", null, ContentValues().apply {
            put("app", app)
            put("text", text)
        }, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun nextBatch(encrypt: (String, ByteArray) -> ByteArray = TrainingDraftEncryption::seal): Batch? {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.rawQuery("SELECT id,through,envelope FROM outbox LIMIT 1", null).use {
                if (it.moveToFirst()) {
                    db.setTransactionSuccessful()
                    return Batch(it.getString(0), it.getLong(1), it.getBlob(2))
                }
            }
            val drafts = JSONArray()
            var bytes = 64
            var through = 0L
            db.rawQuery("SELECT id,app,text FROM drafts ORDER BY id LIMIT 100", null).use { rows ->
                while (rows.moveToNext()) {
                    val draft = JSONObject().put("app", rows.getString(1)).put("text", rows.getString(2))
                    bytes += draft.toString().toByteArray(Charsets.UTF_8).size + 1
                    if (bytes > 96 * 1024) break
                    through = rows.getLong(0)
                    drafts.put(draft)
                }
            }
            val batch = if (through == 0L) null else {
                val id = UUID.randomUUID().toString()
                val body = JSONObject().put("schemaVersion", 1).put("drafts", drafts).toString()
                val envelope = encrypt(id, body.toByteArray(Charsets.UTF_8))
                db.insertOrThrow("outbox", null, ContentValues().apply {
                    put("id", id)
                    put("through", through)
                    put("envelope", envelope)
                })
                Batch(id, through, envelope)
            }
            db.setTransactionSuccessful()
            return batch
        } finally {
            db.endTransaction()
        }
    }

    fun acknowledge(batch: Batch) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (db.delete("outbox", "id=? AND through=?", arrayOf(batch.id, batch.through.toString())) == 1) {
                db.delete("drafts", "id<=?", arrayOf(batch.through.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}

internal object TrainingDraftEncryption {
    // Public key paired with the inbox's persistent decryption key on Unraid.
    private const val PUBLIC_KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEAq17TziY2MzgwfNH7L9YKFMXyqsVlff7YztsWDkcVx0ePL3Nk0LlQNUmupfHU0PTo5963dHcKyWwg7XEwZb+uDJo0/kyYc1qY2ACuhe/nx0eam7cYOSX7s2z7SWICZ3QaqruSQQSB5b0nZST24FsJtlPLQQCoJQSP5lDlgR+8//7Zis4k2RvLCE17eOJv+2HTj+IYPWkyfx0aVhwiVJEAha/6HhU25L5uR/AYNfauhaqqL8+v+Yc1Wf8N6umiGUGLrWMOyTyTGUDV37NhIrH2kZhWRWBbqdvGxIwr2eSiJ/PHSp4V/InBJi0z5511thq6JDuPiTHUSbEF9Ib2xSIfzWmCU7G7w6Vj4noweMWM+2wpNSeKK4Buy7OolfD4kFrCY21Z/Nk+m9oDkVbQqgQPJBd1Yu1UKLBafXrNzWexoSwXDcwBlyyoD55sy+7rTkdkTwAIxX6RjJjnif8lfxb4XnfNYbnIJOVZpU2GYPjTohbg1tNJ+HMd19rsnR3j+ytFAgMBAAE="
    private val key by lazy {
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(PUBLIC_KEY, Base64.DEFAULT)))
    }

    fun seal(id: String, drafts: ByteArray): ByteArray {
        val contentKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val wrapper = Cipher.getInstance("RSA/ECB/OAEPPadding")
        wrapper.init(Cipher.ENCRYPT_MODE, key,
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT))
        val wrapped = wrapper.doFinal(contentKey.encoded)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, contentKey)
        cipher.updateAAD("YboardDraftBatch1:$id".toByteArray(Charsets.US_ASCII))
        return "YBT1".toByteArray(Charsets.US_ASCII) + wrapped + cipher.iv + cipher.doFinal(drafts)
    }
}
