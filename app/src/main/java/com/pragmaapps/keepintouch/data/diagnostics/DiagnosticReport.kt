package com.pragmaapps.keepintouch.data.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One saved call event, reduced to what says what happened - no name, number, notification text or key. */
data class OutcomeRow(
    val episodeId: String,
    val source: String,
    val direction: String,
    val connected: Boolean,
    val durationSec: Long?,
    val qualified: Boolean,
    val state: String,
    val outcome: String,
    val attempts: Int,
    val ageMinutes: Long
)

/**
 * Builds the Markdown diagnostic report the debug build exports. Everything in it is already
 * privacy-safe by construction (see [DiagnosticJournal.sanitize] and [OutcomeRow]); the
 * [metadata] values are sanitized again here so nothing free-form can slip in.
 */
object DiagnosticReport {
    fun markdown(
        generatedAtMs: Long,
        metadata: Map<String, String>,
        outcomes: List<OutcomeRow>,
        records: List<JournalRecord>
    ): String = buildString {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        appendLine("# In Touch - call detection diagnostics")
        appendLine()
        appendLine("Generated: ${format.format(Date(generatedAtMs))}")
        appendLine()
        appendLine("> Contains no phone numbers, contact names, notification text, notification keys or contact ids.")
        appendLine("> Safe to share. Correlation ids are random and only link records to each other.")
        appendLine()
        appendLine("## Device and app")
        appendLine()
        metadata.forEach { (k, v) -> appendLine("- **${DiagnosticJournal.sanitize(k)}**: ${DiagnosticJournal.sanitize(v)}") }
        appendLine()
        appendLine("## Call events (what happened to each detected call)")
        appendLine()
        if (outcomes.isEmpty()) {
            appendLine("_No call events saved._")
        } else {
            appendLine("| episode | source | direction | connected | duration s | qualified | state | outcome | attempts | age min |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|")
            outcomes.forEach {
                appendLine(
                    "| ${DiagnosticJournal.sanitize(it.episodeId)} | ${DiagnosticJournal.sanitize(it.source)} | ${DiagnosticJournal.sanitize(it.direction)} | " +
                        "${it.connected} | ${it.durationSec ?: "-"} | ${it.qualified} | ${DiagnosticJournal.sanitize(it.state)} | " +
                        "${DiagnosticJournal.sanitize(it.outcome)} | ${it.attempts} | ${it.ageMinutes} |"
                )
            }
        }
        appendLine()
        appendLine("## Event counts")
        appendLine()
        records.groupingBy { "${it.stage}/${it.event}" }.eachCount().toSortedMap().forEach { (k, n) -> appendLine("- $k: $n") }
        appendLine()
        appendLine("## Journal (${records.size} records, oldest first)")
        appendLine()
        appendLine("| time | process | stage | event | correlation | details |")
        appendLine("|---|---|---|---|---|---|")
        records.forEach {
            appendLine("| ${format.format(Date(it.atMs))} | ${it.processId} | ${it.stage} | ${it.event} | ${it.correlationId} | ${it.details} |")
        }
    }
}
