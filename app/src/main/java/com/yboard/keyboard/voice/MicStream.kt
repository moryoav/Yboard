package com.yboard.keyboard.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import kotlin.math.pow
import kotlin.math.sqrt

/** Captures one complete WAV on its own thread. Listener calls come from that thread. */
class MicStream(private val listener: Listener) : VoiceRecorder {
    interface Listener {
        /** How loud the last [LEVEL_MS] were, from 0 to 1. */
        fun onLevel(level: Float)
        /** [message] says why it ended by itself. */
        fun onRecordingComplete(wav: ByteArray, message: String? = null)
        fun onRecordingError(message: String)
    }

    @Volatile private var running = false

    override fun start() {
        if (running) return
        running = true
        Thread({ record() }, "yboard-mic").start()
    }

    override fun stop() {
        running = false
    }

    @SuppressLint("MissingPermission")
    private fun open(rate: Int): AudioRecord? {
        return try {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) return null
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min * 2, rate * 2 / 5),
            )
            if (recorder.state == AudioRecord.STATE_INITIALIZED) recorder else {
                recorder.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun record() {
        val rate = OpenAi.SAMPLE_RATE
        var factor = 1
        val recorder = open(rate) ?: open(rate * 2)?.also { factor = 2 }
        if (recorder == null) {
            running = false
            listener.onRecordingError("Couldn't open the microphone. Is another app using it?")
            return
        }

        val raw = ShortArray(rate * factor / 50)
        val frame = ByteArray(raw.size * 2 / factor)
        val audio = ByteArrayOutputStream()
        var message: String? = null
        try {
            recorder.startRecording()
            var energy = 0.0
            var measured = 0
            while (running) {
                val read = recorder.read(raw, 0, raw.size)
                check(read >= 0) { "Microphone read failed" }
                val samples = read / factor
                if (samples == 0) continue
                if (audio.size() + samples * 2 > MAX_PCM_BYTES) {
                    message = "A recording can last 8:40 minutes, so this one ended here."
                    break
                }

                for (i in 0 until samples) {
                    val sample = if (factor == 2) (raw[i * 2].toInt() + raw[i * 2 + 1]) / 2 else raw[i].toInt()
                    frame[i * 2] = sample.toByte()
                    frame[i * 2 + 1] = (sample shr 8).toByte()
                    energy += sample.toDouble() * sample
                }
                audio.write(frame, 0, samples * 2)
                measured += samples
                if (measured >= rate * LEVEL_MS / 1000) {
                    listener.onLevel(loudness(sqrt(energy / measured) / Short.MAX_VALUE))
                    energy = 0.0
                    measured = 0
                }
            }
        } catch (_: Exception) {
            message = "The microphone stopped working."
        } finally {
            running = false
            runCatching { recorder.stop() }
            recorder.release()
        }

        if (audio.size() == 0) listener.onRecordingError(message ?: "No audio was recorded.")
        else listener.onRecordingComplete(Wav.encode(audio.toByteArray(), rate), message)
    }

    companion object {
        private const val MAX_PCM_BYTES = 25_000_000 - Wav.HEADER_BYTES
        const val LEVEL_MS = 60

        /** Raises a quiet voice a little, so that it shows next to a loud one. */
        internal fun loudness(rms: Double): Float = (rms * 6).pow(0.75).toFloat().coerceIn(0f, 1f)
    }
}
