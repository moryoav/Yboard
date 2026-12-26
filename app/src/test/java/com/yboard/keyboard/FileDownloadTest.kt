package com.yboard.keyboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.random.Random

/** Downloads from a small server on this computer that breaks off, starts over and sends wrong files. */
class FileDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val content = Random(7).nextBytes(400_000)
    private val part by lazy { File(folder.root, "file.part") }

    /** Gives the first request the first of the [answers], and so on. [asked] lists from which byte on each one wanted the file. */
    private class Server(vararg answers: (from: Int, out: OutputStream) -> Unit) : AutoCloseable {
        private val socket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val url = "http://127.0.0.1:${socket.localPort}/file"
        val asked = CopyOnWriteArrayList<Int>()

        init {
            thread(isDaemon = true) {
                try {
                    for (answer in answers) socket.accept().use { client ->
                        val reader = client.getInputStream().bufferedReader()
                        val request = generateSequence { reader.readLine()?.ifEmpty { null } }.joinToString("\n")
                        val from = Regex("Range: bytes=(\\d+)-").find(request)?.groupValues?.get(1)?.toInt() ?: 0
                        asked += from
                        answer(from, client.getOutputStream())
                    }
                } catch (_: IOException) {}
            }
        }

        override fun close() = socket.close()
    }

    private fun OutputStream.head(status: String, length: Int, vararg more: String) =
        write((listOf("HTTP/1.1 $status", "Connection: close", "Content-Length: $length") + more).joinToString("\r\n", postfix = "\r\n\r\n").toByteArray())

    /** The whole file, of which only [sent] bytes arrive. */
    private fun whole(bytes: ByteArray = content, sent: Int = bytes.size) = { _: Int, out: OutputStream ->
        out.head("200 OK", bytes.size)
        out.write(bytes, 0, sent)
    }

    private val rest = { from: Int, out: OutputStream ->
        out.head("206 Partial Content", content.size - from, "Content-Range: bytes $from-${content.size - 1}/${content.size}")
        out.write(content, from, content.size - from)
    }

    private fun download(url: String): FileDownload {
        val hash = File(folder.root, "original").apply { writeBytes(content) }.sha256()
        return FileDownload(url, part, content.size.toLong(), hash, retryMs = 10)
    }

    @Test fun goesOnWhereTheConnectionBroke() {
        // The second request gets no answer at all. That is not yet a reason to give up.
        Server(whole(sent = 100_000), { _, _ -> }, rest).use { server ->
            val seen = mutableListOf<Long>()
            download(server.url).run({ false }) { seen += it }
            assertArrayEquals(content, part.readBytes())
            assertEquals(listOf(0, 100_000, 100_000), server.asked.toList())
            assertEquals(0L, seen.first())
            assertEquals(content.size.toLong(), seen.last())
        }
    }

    @Test fun keepsWhatHasArrivedWhenYouStop() {
        val hold = CountDownLatch(1)
        Server({ from, out -> whole(sent = 100_000)(from, out); hold.await() }, rest).use { server ->
            val stopped = download(server.url)
            var failure: Exception? = null
            val work = thread { try { stopped.run({ false }) {} } catch (e: Exception) { failure = e } }
            while (part.length() < 100_000) Thread.sleep(5)
            stopped.stop()
            work.join(5_000)
            hold.countDown()
            assertNull("You know why it stopped", stopped.explain(checkNotNull(failure)))
            assertEquals(100_000L, part.length())

            download(server.url).run({ false }) {}
            assertArrayEquals(content, part.readBytes())
            assertEquals(listOf(0, 100_000), server.asked.toList())
        }
    }

    @Test fun startsOverIfTheServerSendsEverythingAgain() {
        part.writeBytes(content.copyOf(1_000))
        Server(whole()).use { server ->
            download(server.url).run({ false }) {}
            assertEquals(listOf(1_000), server.asked.toList())
        }
        assertArrayEquals(content, part.readBytes())
    }

    @Test fun usesAFileThatWasAlreadyComplete() {
        part.writeBytes(content)
        Server().use { server ->
            download(server.url).run({ false }) {}
            assertTrue(server.asked.isEmpty())
        }
    }

    @Test fun movesToMobileDataOnlyWhenYouSaySo() {
        Server(whole(sent = 100_000), rest).use { server ->
            var mobileData = false
            val download = download(server.url)
            val error = assertThrows(IllegalStateException::class.java) {
                download.run({ mobileData.also { mobileData = true } }) {}
            }
            assertEquals("Wi-Fi dropped out, so the download stopped. Resuming uses mobile data.", download.explain(error))
            assertEquals(100_000L, part.length())

            download(server.url).run({ true }) {}
            assertArrayEquals(content, part.readBytes())
        }
    }

    @Test fun saysAtOnceWhenThereIsNoConnection() {
        Server({ _, _ -> }, whole()).use { server ->
            val download = download(server.url)
            val error = assertThrows(IOException::class.java) { download.run({ false }) {} }
            assertEquals("No connection to the download server. Check your internet and try again.", download.explain(error))
            assertEquals(1, server.asked.size)
        }
    }

    @Test fun refusesAWrongFileAndAMissingOne() {
        Server(whole(ByteArray(content.size)), { _, out -> out.head("404 Not Found", 0) }).use { server ->
            val wrong = assertThrows(IllegalStateException::class.java) { download(server.url).run({ false }) {} }
            assertEquals("The download did not pass verification. Try again.", wrong.message)
            assertFalse(part.exists())
            val missing = assertThrows(IllegalStateException::class.java) { download(server.url).run({ false }) {} }
            assertEquals("The download server returned HTTP 404. Try again later.", missing.message)
        }
    }
}
