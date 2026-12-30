package de.lorafunk

import org.junit.Assert.*
import org.junit.Test

class TranscriptTest {
    @Test fun segmentsSurvivePausesWithoutDuplicates() {
        val t = Transcript()
        t.preview("hallo"); t.preview("hallo zusammen"); t.commit("Hallo zusammen.")
        t.preview("wie geht"); t.preview("")
        assertEquals("Hallo zusammen. wie geht", t.text)
        t.commit("Wie geht's?")
        assertEquals("Hallo zusammen. Wie geht's?", t.text)
    }

    @Test fun emptyResultKeepsPreview() {
        val t = Transcript()
        t.preview("ich komme"); t.commit(null); t.commit("  ")
        assertEquals("ich komme", t.text)
    }

    @Test fun clearStartsFresh() {
        val t = Transcript()
        t.commit("alt"); t.preview("rest"); t.clear()
        assertTrue(t.isEmpty)
    }
}
