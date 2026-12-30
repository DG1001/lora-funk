package de.lorafunk

/** Sammelt fertige Abschnitte und den noch vorläufigen Rest einer Aufnahme. */
class Transcript {
    private val segments = ArrayList<String>()
    private var partial = ""

    val text get() = (segments + partial).filter { it.isNotEmpty() }.joinToString(" ")
    val isEmpty get() = text.isEmpty()

    fun clear() { segments.clear(); partial = "" }

    /** Vorläufige Ergebnisse ersetzen einander. Leere kommen vor und löschen nichts. */
    fun preview(s: String?) { s?.trim()?.takeIf { it.isNotEmpty() }?.let { partial = it } }

    /** Endgültiger Abschnitt. Ist er leer, zählt das letzte vorläufige Ergebnis. */
    fun commit(s: String?) {
        val final = s?.trim().orEmpty().ifEmpty { partial }
        if (final.isNotEmpty()) segments += final
        partial = ""
    }
}
