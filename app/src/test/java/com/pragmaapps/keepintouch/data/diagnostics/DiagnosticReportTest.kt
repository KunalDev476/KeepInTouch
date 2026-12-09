package com.pragmaapps.keepintouch.data.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {
    @Test
    fun `report contains the journal and outcomes but nothing personal`() {
        val records = listOf(JournalRecord(1_700_000_000_000, "p1", "EPISODE", "EPISODE_FINALIZED", "abcd1234", "direction=outgoing,qualified=true"))
        val outcomes = listOf(OutcomeRow("abcd1234", "whatsapp", "OUTGOING", true, 40, true, "COMPLETED", "COMPLETED_SCHEDULE", 0, 5))
        val md = DiagnosticReport.markdown(1_700_000_100_000, linkedMapOf("model" to "Pixel 9", "note" to "Alice +1 555 123"), outcomes, records)
        assertTrue("EPISODE_FINALIZED" in md)
        assertTrue("COMPLETED_SCHEDULE" in md)
        assertTrue("abcd1234" in md)
        assertFalse("metadata values are sanitized again", "Alice +1 555 123" in md)
        assertTrue("2023-11-14" in md)
    }

    @Test
    fun `empty journal still produces a readable report`() {
        val md = DiagnosticReport.markdown(0, emptyMap(), emptyList(), emptyList())
        assertTrue("No call events saved" in md)
        assertTrue("0 records" in md)
    }
}
