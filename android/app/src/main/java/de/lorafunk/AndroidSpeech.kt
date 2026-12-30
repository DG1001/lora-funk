package de.lorafunk

import android.annotation.TargetApi
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * Androids Erkennung direkt auf dem Gerät (ab Android 12).
 * Ab Android 13 nimmt die App selbst durchgehend auf, damit Sprechpausen nichts verschlucken.
 * Geht das nicht, wird die Erkennung nach jeder Pause neu gestartet, solange die Taste gehalten wird.
 */
@TargetApi(31)
class AndroidSpeech(
    private val context: Context,
    private val onListening: () -> Unit,
    private val onPartial: (String) -> Unit,
    private val onText: (String) -> Unit,
    private val onBroken: (String) -> Unit,
) : RecognitionListener {
    enum class Support { READY, DOWNLOADABLE, PENDING, MISSING }

    companion object {
        private const val TAG = "AndroidSpeech"
        fun available(context: Context) =
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        .also { it.setRecognitionListener(this) }
    private val transcript = Transcript()
    private var pipe: PcmPipe? = null
    private var continuous = Build.VERSION.SDK_INT >= 33
    private var held = false
    private var busyRetries = 0
    private var language = "de-DE"
    var active = false; private set

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        if (Build.VERSION.SDK_INT >= 33)
            putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
    }

    /** Prüft, ob das deutsche Sprachpaket installiert ist. Vor Android 13 lässt sich das nicht abfragen. */
    fun check(result: (Support) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) return result(Support.READY)
        // Eigene Instanz: Nach der Antwort trennt der Dienst und meldet oft noch Fehler 11 hinterher.
        val probe = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        var answered = false
        fun answer(s: Support) {
            if (answered) return
            answered = true
            handler.post { probe.destroy() }
            result(s)
        }
        probe.checkRecognitionSupport(intent(), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(s: RecognitionSupport) {
                fun german(l: List<String>) = l.firstOrNull { it == "de-DE" } ?: l.firstOrNull { it.startsWith("de") }
                Log.i(TAG, "Installiert: ${s.installedOnDeviceLanguages}, ladbar: ${german(s.supportedOnDeviceLanguages)}")
                val installed = german(s.installedOnDeviceLanguages)
                answer(when {
                    installed != null -> { language = installed; Support.READY }
                    german(s.pendingOnDeviceLanguages) != null -> Support.PENDING
                    german(s.supportedOnDeviceLanguages) != null -> Support.DOWNLOADABLE
                    else -> Support.MISSING
                })
            }
            override fun onError(error: Int) {
                if (!answered) Log.w(TAG, "Prüfung fehlgeschlagen: $error")
                answer(Support.MISSING)
            }
        })
    }

    fun download() { if (Build.VERSION.SDK_INT >= 33) recognizer.triggerModelDownload(intent()) }

    fun start(): Boolean {
        if (active) return false
        transcript.clear(); busyRetries = 0
        held = true; active = true
        if (continuous) {
            pipe = PcmPipe.open()
            if (pipe == null) continuous = false
        }
        listen()
        // Mit eigener Aufnahme läuft das Mikrofon schon, sonst erst ab onReadyForSpeech.
        if (pipe != null) onListening()
        return true
    }

    private fun listen() {
        val i = intent()
        val p = pipe
        if (p != null && Build.VERSION.SDK_INT >= 33) {
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, p.source)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, PcmPipe.RATE)
            // Sitzung läuft über Pausen hinweg, bis die Aufnahme endet.
            i.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }
        recognizer.startListening(i)
    }

    fun stop() {
        held = false
        handler.postDelayed(stopNow, 300) // letztes Wort nicht abschneiden
        handler.postDelayed(giveUp, 10_000)
    }

    fun close() {
        active = false; held = false
        handler.removeCallbacksAndMessages(null)
        closePipe()
        recognizer.destroy()
    }

    private fun closePipe() { pipe?.close(); pipe = null }

    private val stopNow = Runnable { if (active) pipe?.stop() ?: recognizer.stopListening() }
    private val giveUp = Runnable { if (active) { Log.w(TAG, "Keine Antwort"); recognizer.cancel(); finish() } }
    private val resume = Runnable { if (active) { if (held) listen() else finish() } }

    private fun finish() {
        active = false; held = false
        handler.removeCallbacksAndMessages(null)
        closePipe()
        transcript.commit(null)
        onText(transcript.text)
    }

    /** Dieses Handy kann keine durchgehende Aufnahme auswerten: ab jetzt mit Neustart bei Pausen. */
    private fun leaveContinuous(why: String) {
        Log.w(TAG, "Durchgehende Aufnahme nicht möglich: $why")
        continuous = false
        closePipe()
        if (held) { recognizer.cancel(); handler.postDelayed(resume, 200) } else finish()
    }

    private fun best(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()

    override fun onReadyForSpeech(params: Bundle?) { if (active && held) onListening() }

    override fun onPartialResults(b: Bundle?) {
        if (!active) return
        transcript.preview(best(b))
        onPartial(transcript.text)
    }

    override fun onSegmentResults(b: Bundle) {
        if (!active) return
        transcript.commit(best(b))
        onPartial(transcript.text)
    }

    override fun onEndOfSegmentedSession() {
        if (!active) return
        if (held) leaveContinuous("Sitzung vorzeitig beendet") else finish()
    }

    override fun onResults(b: Bundle?) {
        if (!active) return
        transcript.commit(best(b))
        when {
            !held -> finish()
            pipe != null -> leaveContinuous("keine Abschnitte")
            else -> handler.postDelayed(resume, 50)
        }
    }

    override fun onError(error: Int) {
        if (!active) return
        Log.w(TAG, "Fehler $error, gehalten=$held, durchgehend=${pipe != null}")
        transcript.commit(null)
        val nothingHeard = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        when {
            nothingHeard && !held -> finish()
            pipe != null -> leaveContinuous("Fehler $error")
            nothingHeard -> handler.postDelayed(resume, 100)
            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY && held && busyRetries++ < 3 ->
                handler.postDelayed(resume, 300)
            !held && !transcript.isEmpty -> finish()
            else -> { onBroken("Android-Erkennung: Fehler $error"); finish() }
        }
    }

    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rms: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onEvent(type: Int, params: Bundle?) {}
}
