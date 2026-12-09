package com.pragmaapps.keepintouch.data.diagnostics

import java.io.File
import java.util.concurrent.Executor

/** One journal line. Every field is a fixed token or a number - see [DiagnosticJournal.sanitize]. */
data class JournalRecord(
    val atMs: Long,
    val processId: String,
    val stage: String,
    val event: String,
    val correlationId: String,
    val details: String
)

/**
 * A bounded, append-only local journal of call-detection events. Plain text lines in a file of
 * its own rather than the encrypted app database, so it still records when the database is the
 * thing that is failing - and it never holds anything personal: names, numbers, notification
 * text, notification keys and contact ids have no way in, because every field is restricted to
 * [A-Za-z0-9_.:=-] tokens by [sanitize] and callers only pass enums and numbers (see [Diag]).
 *
 * Retention: at most [maxRecords] records and nothing older than [maxAgeMs], whichever bites
 * first. Writes go through [writer] so a telephony callback on the main thread never waits on disk.
 */
class DiagnosticJournal(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxRecords: Int = DEFAULT_MAX_RECORDS,
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val writer: Executor = Executor { it.run() }
) {
    private val lock = Any()
    private val records = ArrayDeque<JournalRecord>()
    private var loaded = false
    private var appendedSinceCompaction = 0

    fun append(record: JournalRecord) {
        val clean = record.copy(
            processId = sanitize(record.processId),
            stage = sanitize(record.stage),
            event = sanitize(record.event),
            correlationId = sanitize(record.correlationId),
            details = sanitize(record.details)
        )
        synchronized(lock) {
            ensureLoaded()
            records.addLast(clean)
            prune()
            appendedSinceCompaction++
            val compact = appendedSinceCompaction >= maxRecords / 2
            val snapshot = if (compact) records.toList() else null
            if (compact) appendedSinceCompaction = 0
            writer.execute { persist(clean, snapshot) }
        }
    }

    /** Oldest first. */
    fun snapshot(): List<JournalRecord> = synchronized(lock) {
        ensureLoaded()
        prune()
        records.toList()
    }

    fun clear() = synchronized(lock) {
        records.clear()
        loaded = true
        appendedSinceCompaction = 0
        writer.execute { runCatching { file.delete() } }
    }

    private fun prune() {
        val cutoff = clock() - maxAgeMs
        while (records.isNotEmpty() && (records.size > maxRecords || records.first().atMs < cutoff)) records.removeFirst()
    }

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        runCatching {
            if (file.exists()) file.useLines { lines -> lines.forEach { parse(it)?.let(records::addLast) } }
        }
        prune()
    }

    private fun persist(record: JournalRecord, compactTo: List<JournalRecord>?) {
        runCatching {
            file.parentFile?.mkdirs()
            if (compactTo != null) {
                val tmp = File(file.path + ".tmp")
                tmp.writeText(compactTo.joinToString("") { format(it) + "\n" })
                if (!tmp.renameTo(file)) { file.writeText(tmp.readText()); tmp.delete() }
            } else {
                file.appendText(format(record) + "\n")
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_RECORDS = 2_000
        const val DEFAULT_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        private val ALLOWED = Regex("[^A-Za-z0-9_.:=,-]")

        /** Anything outside the token alphabet - spaces, quotes, tabs, newlines, symbols - becomes '?'. */
        fun sanitize(value: String): String = value.replace(ALLOWED, "?").take(200)

        fun format(r: JournalRecord): String =
            listOf(r.atMs, r.processId, r.stage, r.event, r.correlationId, r.details).joinToString("\t")

        fun parse(line: String): JournalRecord? {
            val parts = line.split('\t')
            if (parts.size < 6) return null
            return JournalRecord(parts[0].toLongOrNull() ?: return null, parts[1], parts[2], parts[3], parts[4], parts[5])
        }
    }
}
