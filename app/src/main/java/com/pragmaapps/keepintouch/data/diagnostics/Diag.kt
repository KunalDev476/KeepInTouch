package com.pragmaapps.keepintouch.data.diagnostics

import android.content.Context
import com.pragmaapps.keepintouch.data.logging.AppLogger
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors

/** Where diagnostics go. Swapped for a recording sink in unit tests. */
interface DiagSink {
    fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String)
}

/** A fixed identifier from code (such as an exception class name) - never text that came from a user or a notification. */
@JvmInline
value class Code(val value: String)

/**
 * The one entry point for call-detection diagnostics. Each call lands in the local
 * [DiagnosticJournal] (survives without Firebase), as a typed Crashlytics breadcrumb, and in
 * Logcat. Details are restricted to Boolean, Int, Long and enum values (anything else is
 * replaced with "?"), the same guarantee [Breadcrumbs] gives - so a name, number or notification
 * text cannot be passed through by mistake. Never throws.
 */
object Diag {
    // Declared first: processId below is computed during object initialization and needs it.
    private val RANDOM = SecureRandom()

    @Volatile
    var sink: DiagSink = NoopSink

    /** The production journal, once installed; null in unit tests. */
    @Volatile
    var journal: DiagnosticJournal? = null
        private set

    /** Random per process; ties every record of one app run together. */
    @Volatile
    var processId: String = newId()
        private set

    fun log(stage: DiagStage, event: DiagEvent, correlationId: String = NO_CORRELATION, vararg details: Pair<String, Any?>) {
        try {
            sink.record(stage, event, correlationId, formatDetails(details))
        } catch (t: Throwable) {
            // Diagnostics must never be what breaks call detection.
        }
    }

    fun newId(): String {
        val bytes = ByteArray(4).also { RANDOM.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun formatDetails(details: Array<out Pair<String, Any?>>): String =
        details.joinToString(",") { (k, v) -> "$k=${safe(v)}" }

    private fun safe(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Int, is Long -> value.toString()
        is Enum<*> -> value.name.lowercase()
        is Code -> value.value
        else -> "?"
    }

    /** Wires the production sink. Called once from Application.onCreate. */
    fun install(context: Context): DiagnosticJournal {
        val journal = DiagnosticJournal(
            File(context.filesDir, "diagnostics/journal.log"),
            writer = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-journal").apply { isDaemon = true } }
        )
        this.journal = journal
        sink = ProductionSink(journal)
        return journal
    }

    const val NO_CORRELATION = "-"

    private object NoopSink : DiagSink {
        override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) = Unit
    }

    private class ProductionSink(private val journal: DiagnosticJournal) : DiagSink {
        override fun record(stage: DiagStage, event: DiagEvent, correlationId: String, details: String) {
            journal.append(JournalRecord(System.currentTimeMillis(), processId, stage.name, event.name, correlationId, details))
            Breadcrumbs.log(Breadcrumb.DIAG, "stage" to stage, "event" to event)
            AppLogger.d("Diag", "${stage.name}/${event.name} corr=$correlationId $details")
        }
    }
}
