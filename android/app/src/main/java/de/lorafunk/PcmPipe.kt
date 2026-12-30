package de.lorafunk

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Nimmt durchgehend auf und schreibt den Ton in eine Pipe, aus der die Erkennung liest.
 * Der große Puffer überbrückt die Zeit, bis die Erkennung bereit ist.
 */
@SuppressLint("MissingPermission")
class PcmPipe private constructor(private val record: AudioRecord) {
    companion object {
        const val RATE = 16_000
        private const val BUFFER_BYTES = RATE * 2 * 10 // 10 Sekunden

        /** null, wenn das Mikrofon nicht verfügbar ist. */
        fun open(): PcmPipe? {
            val record = try {
                AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, BUFFER_BYTES)
            } catch (e: IllegalArgumentException) { return null }
            if (record.state == AudioRecord.STATE_INITIALIZED) {
                record.startRecording()
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return PcmPipe(record)
            }
            record.release()
            return null
        }
    }

    private val pipe = ParcelFileDescriptor.createPipe()
    val source: ParcelFileDescriptor get() = pipe[0]
    @Volatile private var running = true

    init {
        thread(name = "PcmPipe") {
            val chunk = ByteArray(RATE / 10 * 2) // 100 ms
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                    while (running) {
                        val n = record.read(chunk, 0, chunk.size)
                        if (n <= 0) break
                        out.write(chunk, 0, n)
                    }
                    // Beim Loslassen den Rest aus dem Puffer noch mitgeben.
                    record.stop()
                    while (true) {
                        val n = record.read(chunk, 0, chunk.size, AudioRecord.READ_NON_BLOCKING)
                        if (n <= 0) break
                        out.write(chunk, 0, n)
                    }
                }
            } catch (e: IOException) {
                Log.w("PcmPipe", "Erkennung liest nicht mehr: ${e.message}")
            } finally {
                record.release()
            }
        }
    }

    /** Aufnahme beenden. Das Pipe-Ende sagt der Erkennung, dass nichts mehr kommt. */
    fun stop() { running = false }

    /** Leseseite schließen, sobald die Erkennung fertig ist. Löst auch einen blockierten Schreiber. */
    fun close() { running = false; runCatching { pipe[0].close() } }
}
