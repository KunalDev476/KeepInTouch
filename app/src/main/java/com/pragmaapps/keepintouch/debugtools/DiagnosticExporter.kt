package com.pragmaapps.keepintouch.debugtools

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.pragmaapps.keepintouch.data.diagnostics.CallDetectionState
import com.pragmaapps.keepintouch.data.diagnostics.DeviceInfo
import com.pragmaapps.keepintouch.data.diagnostics.Diag
import com.pragmaapps.keepintouch.data.diagnostics.DiagnosticReport
import com.pragmaapps.keepintouch.data.diagnostics.OutcomeRow
import com.pragmaapps.keepintouch.data.permissions.AppPermission
import com.pragmaapps.keepintouch.data.permissions.AppPermissions
import com.pragmaapps.keepintouch.data.permissions.DeviceVendor
import com.pragmaapps.keepintouch.data.permissions.OptionalPermission
import com.pragmaapps.keepintouch.domain.repository.CallEventRepository
import com.pragmaapps.keepintouch.notification.WhatsAppCallListenerService
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface DebugEntryPoint {
    fun callEventRepository(): CallEventRepository
}

/** Writes the diagnostic report as a .md file into the phone's Downloads folder, and shares it. */
object DiagnosticExporter {

    data class Exported(val uri: Uri, val fileName: String, val recordCount: Int)

    suspend fun export(context: Context): Exported {
        val now = System.currentTimeMillis()
        val records = Diag.journal?.snapshot().orEmpty()
        val repository = EntryPointAccessors.fromApplication(context.applicationContext, DebugEntryPoint::class.java).callEventRepository()
        val outcomes = repository.observeAll().first().take(100).map {
            OutcomeRow(
                episodeId = it.episodeId.ifEmpty { "-" },
                source = it.packageName.substringAfterLast('.').take(24),
                direction = it.direction.name,
                connected = it.connected,
                durationSec = it.inferredDurationMs?.div(1000),
                qualified = it.qualified,
                state = it.processingState.name,
                outcome = it.outcome?.name ?: "-",
                attempts = it.attemptCount,
                ageMinutes = (now - it.postTime) / 60_000
            )
        }
        val markdown = DiagnosticReport.markdown(now, metadata(context), outcomes, records)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        val fileName = "intouch-diagnostics-$stamp.md"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "text/markdown")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not create the file in Downloads")
        resolver.openOutputStream(uri)?.use { it.write(markdown.toByteArray()) } ?: error("Could not write the file")
        return Exported(uri, fileName, records.size)
    }

    fun shareIntent(exported: Exported): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, exported.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        },
        "Share diagnostics"
    )

    private fun metadata(context: Context): Map<String, String> = linkedMapOf(
        "app_version" to "${DeviceInfo.appVersionName(context)} (${DeviceInfo.appVersionCode(context)})",
        "build_variant" to "debug",
        "process_id" to Diag.processId,
        "manufacturer" to DeviceInfo.manufacturer,
        "brand" to DeviceInfo.brand,
        "model" to DeviceInfo.model,
        "android" to "${DeviceInfo.androidRelease} (sdk ${DeviceInfo.sdk})",
        "os_build_incremental" to DeviceInfo.buildIncremental,
        "oem_version" to DeviceInfo.oemVersion,
        "vendor_verified_for_call_screening" to DeviceVendor.isVerified.toString(),
        "tracker_state" to CallDetectionState.trackerState.name.lowercase(),
        "listener_connected" to WhatsAppCallListenerService.isConnected.toString(),
        "perm_notification_access" to AppPermissions.isGranted(context, AppPermission.NOTIFICATION_ACCESS).toString(),
        "perm_phone_state" to AppPermissions.isGranted(context, AppPermission.PHONE_STATE).toString(),
        "perm_call_screening_role" to AppPermissions.isGranted(context, OptionalPermission.CALL_SCREENING).toString(),
        "last_notification_callback_age_s" to CallDetectionState.lastNotificationCallbackAtMs.let {
            if (it == 0L) "never" else ((System.currentTimeMillis() - it) / 1000).toString()
        }
    )
}
