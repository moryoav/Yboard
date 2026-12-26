package com.yboard.keyboard

import android.content.Context
import android.net.ConnectivityManager
import android.system.ErrnoException
import android.system.OsConstants
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Downloads one file of a known size and checksum. What has arrived stays in [part] when the download stops, and the
 * next one goes on from there.
 */
internal class FileDownload(
    private val url: String,
    val part: File,
    private val size: Long,
    private val sha256: String,
    private val retryMs: Long = 3_000,
) {
    private val stop = CountDownLatch(1)
    @Volatile private var call: Call? = null
    private val stopped get() = stop.count == 0L

    fun stop() {
        stop.countDown()
        call?.cancel()
    }

    /**
     * Returns when all of the file is in [part]. Goes on by itself after a short loss of connection, but moves from
     * Wi-Fi to [mobileData] only when you say so.
     */
    fun run(mobileData: () -> Boolean, progress: (Long) -> Unit) {
        val allowed = mobileData()
        var lastProgress: Long? = null
        while (true) {
            val before = part.length()
            try {
                return receive(progress)
            } catch (error: IOException) {
                val now = System.nanoTime()
                if (part.length() > before) lastProgress = now
                if (lastProgress == null || now - lastProgress > PATIENCE_NS || stop.await(retryMs, TimeUnit.MILLISECONDS)) throw error
                check(allowed || !mobileData()) { "Wi-Fi dropped out, so the download stopped. Resuming uses mobile data." }
            }
        }
    }

    private fun receive(progress: (Long) -> Unit) {
        // The app can end after the last byte has arrived, but before the file is used.
        if (part.length() >= size) {
            if (part.sha256() == sha256) return
            check(part.delete())
        }
        var count = part.length()
        progress(count)
        check(checkNotNull(part.parentFile).usableSpace > size - count + 32L * 1024 * 1024) { NO_SPACE }
        val request = Request.Builder().url(url).apply { if (count > 0) header("Range", "bytes=$count-") }.build()
        val current = http.newCall(request)
        call = current
        if (stopped) current.cancel()
        current.execute().use { response ->
            check(response.isSuccessful) { "The download server returned HTTP ${response.code}. Try again later." }
            // A server that ignores Range sends the whole file again.
            if (response.code != 206) count = 0
            else check(response.header("Content-Range")?.startsWith("bytes $count-") == true) { "The download could not be resumed. Try again." }
            var lastUpdate = System.nanoTime()
            FileOutputStream(part, count > 0).use { output ->
                val input = checkNotNull(response.body).byteStream()
                val buffer = ByteArray(BUFFER)
                while (true) {
                    if (stopped) throw IOException("Download stopped")
                    val read = input.read(buffer)
                    if (read < 0) break
                    count += read
                    check(count <= size) { "The download did not match the expected file." }
                    output.write(buffer, 0, read)
                    val now = System.nanoTime()
                    if (now - lastUpdate > UPDATE_NS) { progress(count); lastUpdate = now }
                }
                output.fd.sync()
            }
        }
        if (count < size) throw IOException("The download ended early")
        progress(count)
        if (part.sha256() != sha256) {
            part.delete()
            error("The download did not pass verification. Try again.")
        }
    }

    /** What you can do about [error], instead of the network library's own wording. Nothing if you stopped the download. */
    fun explain(error: Exception): String? = when {
        stopped -> null
        error !is IOException -> error.message ?: "The download failed. Try again."
        (error.cause as? ErrnoException)?.errno == OsConstants.ENOSPC -> NO_SPACE
        else -> "No connection to the download server. Check your internet and try again."
    }

    private companion object {
        const val NO_SPACE = "Not enough free space. Free some storage and try again."
        val PATIENCE_NS = TimeUnit.MINUTES.toNanos(1)
        val UPDATE_NS = TimeUnit.MILLISECONDS.toNanos(200)
        val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(45, TimeUnit.SECONDS).build() }
    }
}

private const val BUFFER = 128 * 1024

internal fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** Whether the connection in use may cost you. */
internal fun Context.onMobileData(): Boolean =
    getSystemService(ConnectivityManager::class.java).run { activeNetwork != null && isActiveNetworkMetered }
