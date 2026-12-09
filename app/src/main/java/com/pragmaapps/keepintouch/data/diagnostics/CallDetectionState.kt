package com.pragmaapps.keepintouch.data.diagnostics

/** Coarse tracker health, exposed to crash reports as a custom key. */
enum class TrackerState { NEVER_REGISTERED, REGISTERED, PARTIAL, PERMISSION_MISSING, UNREGISTERED, FAILED }

/** Where the pipeline last was; set just before each stage so a crash or anomaly report says where it happened. */
enum class ProcessingStage { IDLE, FILTER, QUEUE, EPISODE, FINALIZE, IDENTITY, MATCH, COMPLETE, RECOVERY }

/** Cheap in-process snapshot read by CrashReporter when it attaches custom keys. */
object CallDetectionState {
    @Volatile var trackerState: TrackerState = TrackerState.NEVER_REGISTERED
    @Volatile var processingStage: ProcessingStage = ProcessingStage.IDLE
    @Volatile var lastNotificationCallbackAtMs: Long = 0L
    @Volatile var lastRelevantCallbackAtMs: Long = 0L
}
