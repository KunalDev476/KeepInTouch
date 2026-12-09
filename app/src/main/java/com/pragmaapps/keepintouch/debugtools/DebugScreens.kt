@file:OptIn(ExperimentalMaterial3Api::class)

package com.pragmaapps.keepintouch.debugtools

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.firebase.FirebaseApp
import com.google.firebase.crashlytics.FirebaseCrashlytics
import com.pragmaapps.keepintouch.data.diagnostics.AnomalyReason
import com.pragmaapps.keepintouch.data.diagnostics.Anomaly
import com.pragmaapps.keepintouch.data.diagnostics.DeviceInfo
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagEvent
import com.pragmaapps.keepintouch.data.diagnostics.DiagStage
import com.pragmaapps.keepintouch.data.diagnostics.ProcessingStage
import com.pragmaapps.keepintouch.data.logging.CallAnomaly
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.ui.theme.Spacing
import kotlinx.coroutines.launch

/** A known, harmless exception: how a test non-fatal is recognized in the Firebase console. */
private class FirebaseTestNonFatal(testId: String) : Exception("Crashlytics debug test non-fatal $testId")

private const val PREFS = "debug_firebase_tests"

private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

@Composable
private fun DebugScaffold(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } }
            )
        }
    ) { padding -> Column(Modifier.fillMaxSize().padding(padding)) { content() } }
}

@Composable
private fun NavCard(title: String, subtitle: String, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(bottom = Spacing.sm).clickable(onClick = onClick)) {
        Row(Modifier.padding(Spacing.md).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
        }
    }
}

@Composable
fun DebugScreen(onBack: () -> Unit, onOpenTests: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var exported by remember { mutableStateOf<DiagnosticExporter.Exported?>(null) }
    val recordCount = Diag.journal?.snapshot()?.size ?: 0

    DebugScaffold("Debugging", onBack) {
        Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            Text(
                "Debug build only. None of this exists in a release build.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Export diagnostics", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Saves a .md file to this phone's Downloads folder and offers to share it. It lists what happened to each " +
                            "detected call and the call-detection journal ($recordCount records). It contains no phone numbers, " +
                            "contact names, notification text or contact ids.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = {
                        scope.launch {
                            status = try {
                                val result = DiagnosticExporter.export(context)
                                exported = result
                                "Saved ${result.fileName} to Downloads (${result.recordCount} journal records)."
                            } catch (t: Throwable) {
                                "Export failed: ${t.javaClass.simpleName}"
                            }
                        }
                    }) { Text("Export to Downloads") }
                    exported?.let { result ->
                        OutlinedButton(onClick = { context.startActivity(DiagnosticExporter.shareIntent(result)) }) { Text("Share the file") }
                    }
                    if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
                }
            }
            NavCard("Test cases", "Firebase tests and call-detection scenarios to run on this device", onOpenTests)
        }
    }
}

@Composable
fun TestCasesScreen(onBack: () -> Unit, onOpenFirebase: () -> Unit, onOpenScenarios: () -> Unit) {
    var selfTest by remember { mutableStateOf("") }
    DebugScaffold("Test cases", onBack) {
        Column(Modifier.padding(horizontal = Spacing.lg), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            NavCard("Firebase", "Test non-fatal, test crash, report upload, offline delivery", onOpenFirebase)
            NavCard("Call-detection scenarios", "What to do on the phone, and what the journal should show", onOpenScenarios)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    Text("Journal privacy self-test", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Tries to write a name-like and a number-like value into the journal and checks neither is stored.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = { selfTest = runJournalSelfTest() }) { Text("Run") }
                    if (selfTest.isNotEmpty()) Text(selfTest, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun runJournalSelfTest(): String {
    val journal = Diag.journal ?: return "FAIL: journal not installed"
    val id = Diag.newId()
    Diag.log(DiagStage.TEST, DiagEvent.TEST_EVENT, id, "count" to 1, "leak_name" to "Alice Example", "leak_number" to "+15551234567")
    val record = journal.snapshot().lastOrNull { it.correlationId == id } ?: return "FAIL: record was not written"
    val leaked = "Alice" in record.details || "555" in record.details
    return if (leaked) "FAIL: personal-looking text reached the journal: ${record.details}" else "PASS: stored as '${record.details}'"
}

// commit() (not apply()) on purpose: the test crash id must be on disk before the app is killed a moment later.
@android.annotation.SuppressLint("ApplySharedPref")
@Composable
fun FirebaseTestsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var message by remember { mutableStateOf("") }
    var armedCrash by remember { mutableStateOf(false) }
    val crashlytics = FirebaseCrashlytics.getInstance()
    val sp = prefs(context)

    val manifestCollection = try {
        context.packageManager.getApplicationInfo(context.packageName, android.content.pm.PackageManager.GET_META_DATA)
            .metaData?.get("firebase_crashlytics_collection_enabled")?.toString() ?: "not set (default: on)"
    } catch (t: Throwable) {
        "unreadable"
    }
    val options = try { FirebaseApp.getInstance().options } catch (t: Throwable) { null }

    DebugScaffold("Firebase tests", onBack) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Status", style = MaterialTheme.typography.titleMedium)
                        val lines = listOf(
                            "Firebase initialized" to (options != null).toString(),
                            "Firebase project" to (options?.projectId ?: "-"),
                            "Firebase app id" to (options?.applicationId ?: "-"),
                            "Data collection default" to (runCatching { FirebaseApp.getInstance().isDataCollectionDefaultEnabled }.getOrNull()?.toString() ?: "-"),
                            "Manifest collection flag" to manifestCollection,
                            "Crashed on previous run" to crashlytics.didCrashOnPreviousExecution().toString(),
                            "Last test non-fatal id" to (sp.getString("nonfatal_id", null) ?: "-"),
                            "Last test crash id" to (sp.getString("crash_id", null) ?: "-"),
                            "Process id" to Diag.processId,
                            "Device" to "${DeviceInfo.manufacturer} / ${DeviceInfo.brand} / ${DeviceInfo.model}",
                            "Android / OEM" to "${DeviceInfo.androidRelease} / ${DeviceInfo.oemVersion}"
                        )
                        lines.forEach { (k, v) -> Text("$k: $v", style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            item {
                Button(onClick = {
                    val id = Diag.newId()
                    sp.edit().putString("nonfatal_id", id).apply()
                    crashlytics.setCustomKey("test_id", id)
                    crashlytics.setCustomKey("test_kind", "non_fatal")
                    crashlytics.log("debug_test non_fatal $id")
                    crashlytics.recordException(FirebaseTestNonFatal(id))
                    Diag.log(DiagStage.TEST, DiagEvent.TEST_EVENT, id, "kind" to com.pragmaapps.keepintouch.data.diagnostics.Code("non_fatal"))
                    message = "Recorded test non-fatal $id. The SDK call returned - that does NOT prove delivery. " +
                        "In the Firebase console look for FirebaseTestNonFatal with custom key test_id=$id (can take minutes)."
                }, modifier = Modifier.fillMaxWidth()) { Text("Send test non-fatal") }
            }
            item {
                OutlinedButton(onClick = {
                    val id = Diag.newId()
                    CrashReporter.reportUnthrottled(
                        CallAnomaly.of(Anomaly.STAGE_EXCEPTION, AnomalyReason.EXCEPTION_THROWN, ProcessingStage.IDLE, id, 0, null)
                    )
                    message = "Sent a test anomaly through the real reporting path (AnomalyStageException, correlation $id)."
                }, modifier = Modifier.fillMaxWidth()) { Text("Send test anomaly report") }
            }
            item {
                OutlinedButton(onClick = {
                    crashlytics.sendUnsentReports()
                    message = "Asked Crashlytics to upload any reports waiting on this phone. For the offline test: turn on airplane mode, " +
                        "send a non-fatal, turn it off, then tap this."
                }, modifier = Modifier.fillMaxWidth()) { Text("Upload pending reports now") }
            }
            item {
                Button(
                    onClick = {
                        if (!armedCrash) {
                            armedCrash = true
                            message = "Tap again to crash the app on purpose. Reopen it afterwards; 'Crashed on previous run' should read true and the crash should reach Firebase."
                        } else {
                            val id = Diag.newId()
                            sp.edit().putString("crash_id", id).putLong("crash_at", System.currentTimeMillis()).commit()
                            crashlytics.setCustomKey("test_id", id)
                            crashlytics.setCustomKey("test_kind", "crash")
                            throw RuntimeException("Crashlytics debug test crash $id")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (armedCrash) "Tap again to CRASH the app" else "Trigger test crash") }
            }
            if (message.isNotEmpty()) item { Text(message, style = MaterialTheme.typography.bodyMedium) }
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                        Text("What each test proves", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "- Send test non-fatal: the SDK accepted the report. Delivery is proven only when it shows in the Firebase console.\n" +
                                "- Test crash: after relaunch the previous-run flag is true and the crash appears in the console.\n" +
                                "- Offline: airplane mode on, send a non-fatal, restart the app, airplane mode off, tap Upload - it should appear later.\n" +
                                "- Release mapping: build the release variant, trigger a crash from a release-like build and check the console shows " +
                                "readable class and line names. Debug builds are not obfuscated, so they cannot prove this.\n" +
                                "- Collection under consent: this app has no consent screen; collection is the Firebase default shown above.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}

private data class Scenario(val title: String, val steps: String, val expect: String)

private val SCENARIOS = listOf(
    Scenario(
        "Cellular outgoing, answered",
        "Create a DAILY schedule for a contact (due today). Call them, let it be answered for 20 s or more, hang up. Leave the app closed.",
        "Journal: EPISODE_OPENED, SESSION_ENDED, EPISODE_FINALIZED, PROCESSING_STATE state=completed outcome=completed_schedule. Schedule shows Done."
    ),
    Scenario(
        "Cellular incoming, answered",
        "Have the contact call you, answer for 20 s or more, hang up.",
        "Same as above with direction=incoming. Export and check the call-events table: qualified=true, outcome=completed_schedule."
    ),
    Scenario(
        "Missed / rejected / cancelled",
        "Let a call ring out, reject one, and cancel an outgoing one before answer.",
        "Outcome not_connected or below_threshold - never completed_schedule. No anomaly reports."
    ),
    Scenario(
        "Schedule not due",
        "Make a WEEKLY schedule starting today (next due in 7 days), call the contact for 30 s.",
        "Outcome schedule_not_due. The schedule is NOT marked Done - this is the most common reason a test call 'did not count'."
    ),
    Scenario(
        "WhatsApp outgoing / incoming",
        "Voice-call a saved contact over WhatsApp for 20 s or more, both directions.",
        "FILTER_ACCEPTED with reason call_category or call_type_extra, then the same episode events. No tracker events are involved."
    ),
    Scenario(
        "Listener disconnect during a call",
        "Start a call, then revoke and restore notification access in Settings (or toggle it) while it is active. Finish the call.",
        "LISTENER_DISCONNECTED appears; TRACKER_UNREGISTER does NOT. SESSION_ENDED still arrives when the call ends."
    ),
    Scenario(
        "Process kill, then a call",
        "Swipe the app away, force-stop it, call a contact without reopening the app.",
        "If notification access is still bound Android restarts the process: PROCESS_STARTED then the call events. If nothing appears, Android did not restart us - that is evidence in itself."
    ),
    Scenario(
        "Dual SIM / SIM change",
        "Use each SIM for a call. Insert, remove or switch a SIM or eSIM profile.",
        "TRACKER_SUB_REGISTERED / TRACKER_SUB_REMOVED per subscription id; TRACKER_SUBSCRIPTIONS_CHANGED on a change; a call on every SIM yields SESSION_ENDED."
    ),
    Scenario(
        "Filter diagnosis",
        "Make a call, then export. Look at FILTER events.",
        "No FILTER event for the call => Android never delivered a callback. FILTER_REJECTED with a reason => our filter rejected it. FILTER_ACCEPTED then QUEUE_FAILED => processing failed. Episode events but outcome identity_unavailable or contact_not_found => matching failed. outcome completed_schedule missing but state retry_required => completion failed."
    )
)

@Composable
fun ScenariosScreen(onBack: () -> Unit) {
    DebugScaffold("Call-detection scenarios", onBack) {
        LazyColumn(
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            item {
                Text(
                    "Run on a real phone, then use Debugging > Export diagnostics. Only record a scenario as passed if you actually ran it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(SCENARIOS) { s ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(Spacing.md), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s.title, style = MaterialTheme.typography.titleMedium)
                        Text("Do: ${s.steps}", style = MaterialTheme.typography.bodySmall)
                        Text("Expect: ${s.expect}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
