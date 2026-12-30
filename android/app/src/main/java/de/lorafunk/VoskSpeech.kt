package de.lorafunk

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import org.vosk.android.StorageService

/** Reserve-Erkennung mit Vosk: start() beim Drücken, stop() beim Loslassen, danach kommt onText. */
class VoskSpeech(
    context: Context,
    private val onState: (String?) -> Unit,
    private val onPartial: (String) -> Unit,
    private val onText: (String) -> Unit,
) : RecognitionListener {
    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private val segments = ArrayList<String>()
    private var closed = false

    val ready get() = model != null && speech == null

    init {
        onState("Sprachmodell wird geladen …")
        StorageService.unpack(context.applicationContext, "model-de", "model",
            { m -> if (closed) m.close() else { model = m; onState(null) } },
            { e -> if (!closed) onState("Sprachmodell-Fehler: ${e.message}") })
    }

    fun start(): Boolean {
        val m = model ?: return false
        if (speech != null) return false
        segments.clear()
        return try {
            val r = Recognizer(m, 16000f).also { recognizer = it }
            speech = SpeechService(r, 16000f).also { it.startListening(this) }
            true
        } catch (e: Exception) {
            finish()
            onState("Mikrofon nicht verfügbar: ${e.message}")
            false
        }
    }

    private val stopNow = Runnable { speech?.stop() }

    /** Kurzer Nachlauf, damit das letzte Wort nicht abgeschnitten wird. */
    fun stop() { handler.postDelayed(stopNow, 350) }

    fun close() {
        closed = true
        handler.removeCallbacks(stopNow)
        speech?.cancel()
        finish()
        model?.close()
        model = null
    }

    private fun finish() {
        speech?.shutdown(); speech = null
        recognizer?.close(); recognizer = null
    }

    private fun take(json: String?, key: String) =
        json?.let { runCatching { JSONObject(it).optString(key) }.getOrNull() }?.trim().orEmpty()

    override fun onPartialResult(hypothesis: String?) {
        if (!closed) onPartial((segments + take(hypothesis, "partial")).filter { it.isNotEmpty() }.joinToString(" "))
    }

    override fun onResult(hypothesis: String?) {
        take(hypothesis, "text").takeIf { it.isNotEmpty() }?.let { segments += it }
    }

    override fun onFinalResult(hypothesis: String?) {
        if (closed) return
        onResult(hypothesis)
        finish()
        onText(segments.joinToString(" "))
    }

    override fun onError(e: Exception?) {
        if (closed) return
        finish()
        onState("Aufnahmefehler: ${e?.message}")
        onText("")
    }

    override fun onTimeout() {}
}
