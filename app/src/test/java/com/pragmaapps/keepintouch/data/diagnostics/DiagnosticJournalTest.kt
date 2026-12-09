package com.pragmaapps.keepintouch.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiagnosticJournalTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun record(at: Long, event: String = "E", details: String = "") = JournalRecord(at, "proc", "STAGE", event, "corr", details)
    private fun journal(file: File, now: () -> Long = { 1_000L }, max: Int = 2000, age: Long = DiagnosticJournal.DEFAULT_MAX_AGE_MS) =
        DiagnosticJournal(file, now, max, age)

    @Test
    fun `records persist across a new instance`() {
        val file = File(tmp.root, "j.log")
        journal(file).apply { append(record(10, "A")); append(record(20, "B")) }
        val reloaded = journal(file).snapshot()
        assertEquals(listOf("A", "B"), reloaded.map { it.event })
    }

    @Test
    fun `keeps only the newest max records`() {
        val j = journal(File(tmp.root, "j.log"), max = 5)
        repeat(12) { j.append(record(it.toLong(), "E$it")) }
        assertEquals((7..11).map { "E$it" }, j.snapshot().map { it.event })
    }

    @Test
    fun `retention limit also holds on disk after reload`() {
        val file = File(tmp.root, "j.log")
        journal(file, max = 10).apply { repeat(40) { append(record(it.toLong(), "E$it")) } }
        val reloaded = journal(file, max = 10).snapshot()
        assertEquals(10, reloaded.size)
        assertEquals("E39", reloaded.last().event)
        assertTrue("file must be compacted, not grow forever", file.readLines().size <= 10 + 5)
    }

    @Test
    fun `drops records older than the age limit`() {
        var now = 100L
        val j = journal(File(tmp.root, "j.log"), now = { now }, age = 50)
        j.append(record(60, "old"))
        j.append(record(90, "fresh"))
        now = 130L // old is 70 ms old (> 50), fresh is 40 ms old
        assertEquals(listOf("fresh"), j.snapshot().map { it.event })
    }

    @Test
    fun `personal-looking text cannot be stored`() {
        val j = journal(File(tmp.root, "j.log"))
        j.append(record(1, "E", details = "name=Alice Example,number=+1 (555) 123-4567\nsecond line"))
        val stored = j.snapshot().single()
        assertFalse("Alice" in stored.details && " " in stored.details)
        assertFalse(stored.details.contains(' '))
        assertFalse(stored.details.contains('\n'))
        assertFalse(stored.details.contains('+'))
        assertFalse(stored.details.contains('('))
    }

    @Test
    fun `clear empties memory and disk`() {
        val file = File(tmp.root, "j.log")
        val j = journal(file)
        j.append(record(1))
        j.clear()
        assertTrue(j.snapshot().isEmpty())
        assertTrue(journal(file).snapshot().isEmpty())
    }

    @Test
    fun `corrupt lines are skipped`() {
        val file = File(tmp.root, "j.log").apply { writeText("garbage\n1\t\tbad\n") }
        assertTrue(journal(file).snapshot().isEmpty())
    }
}
