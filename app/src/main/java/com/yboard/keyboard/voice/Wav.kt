package com.yboard.keyboard.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder

object Wav {
    const val HEADER_BYTES = 44

    /** How long a recording from [encode] is. */
    fun seconds(wav: ByteArray, rate: Int): Double = (wav.size - HEADER_BYTES).coerceAtLeast(0) / (rate * 2.0)

    fun encode(pcm: ByteArray, rate: Int): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES + pcm.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(pcm.size); put(pcm)
        }.array()
}
