package com.yboard.keyboard.voice

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE

/** One finished recording in app-private, non-backed-up storage. */
internal class PendingVoiceRecording(private val file: File) {
    // The IME owns this state on the main thread, even if its view closes during the save.
    var isSaving = false
    val isPending: Boolean get() = isSaving || file.isFile

    fun save(wav: ByteArray) {
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            temporary.outputStream().use {
                it.write(wav)
                it.fd.sync()
            }
            Files.move(temporary.toPath(), file.toPath(), ATOMIC_MOVE)
        } finally {
            temporary.delete()
        }
    }

    fun read(): ByteArray = file.readBytes()

    fun remove() {
        Files.deleteIfExists(file.toPath())
    }
}
