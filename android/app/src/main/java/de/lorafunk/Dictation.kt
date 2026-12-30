package de.lorafunk

import android.content.Context
import android.util.Log

/** Wählt die Erkennung: Android auf dem Gerät, wenn Deutsch installiert ist, sonst Vosk. */
class Dictation(
    private val context: Context,
    private var preferVosk: Boolean,
    private val onChange: () -> Unit,
    private val onListening: () -> Unit,
    private val onPartial: (String) -> Unit,
    private val onText: (String) -> Unit,
) {
    private var android: AndroidSpeech? = null
    private var vosk: VoskSpeech? = null
    private var androidReady = false
    private var closed = false
    private var checking = false

    /** Hinweis für die Oberfläche, null wenn alles in Ordnung ist. */
    var note: String? = null; private set
    var canDownload = false; private set

    private val useAndroid get() = androidReady && !preferVosk
    val engine get() = if (useAndroid) "Android" else "Vosk"
    val ready get() = if (useAndroid) android?.active == false else vosk?.ready == true

    init {
        if (AndroidSpeech.available(context)) {
            android = AndroidSpeech(context, onListening, onPartial, onText, ::androidBroken)
            check()
        } else {
            note = "Android-Erkennung fehlt auf diesem Handy, nutze Vosk"
            loadVosk()
        }
    }

    /** Auch nach der Rückkehr in die App aufrufen: Das Sprachpaket kann inzwischen geladen sein. */
    fun check() {
        val a = android ?: return
        if (androidReady || a.active || checking) return
        checking = true
        a.check { support ->
            checking = false
            if (closed) return@check
            androidReady = support == AndroidSpeech.Support.READY
            canDownload = support == AndroidSpeech.Support.DOWNLOADABLE
            note = when (support) {
                AndroidSpeech.Support.READY -> null
                AndroidSpeech.Support.DOWNLOADABLE -> "Bessere Erkennung verfügbar: Menü > Sprachpaket laden (braucht einmal Internet)"
                AndroidSpeech.Support.PENDING -> "Deutsches Sprachpaket wird geladen, bis dahin Vosk"
                AndroidSpeech.Support.MISSING -> "Android-Erkennung kann hier kein Deutsch offline, nutze Vosk"
            }
            Log.i("Dictation", "Android-Erkennung: $support, aktiv: $engine")
            if (!useAndroid) loadVosk()
            onChange()
        }
    }

    private fun androidBroken(reason: String) {
        androidReady = false
        note = "$reason, nutze Vosk"
        loadVosk()
        onChange()
    }

    private fun loadVosk() {
        if (vosk != null || closed) return
        val before = note
        vosk = VoskSpeech(context, { note = it ?: before; onChange() }, onPartial, onText)
    }

    fun download() {
        android?.download()
        canDownload = false
        note = "Deutsches Sprachpaket wird geladen, bis dahin Vosk"
        onChange()
    }

    fun prefer(useVosk: Boolean) {
        preferVosk = useVosk
        if (!useAndroid) loadVosk()
        onChange()
    }

    fun start(): Boolean =
        if (useAndroid) android!!.start()
        else (vosk?.start() == true).also { if (it) onListening() }

    fun stop() { if (android?.active == true) android?.stop() else vosk?.stop() }

    fun close() { closed = true; android?.close(); vosk?.close() }
}
