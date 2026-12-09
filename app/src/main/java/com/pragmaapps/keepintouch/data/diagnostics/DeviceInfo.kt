package com.pragmaapps.keepintouch.data.diagnostics

import android.content.Context
import android.os.Build

/**
 * Non-personal device and build facts for crash reports and the journal. Describes the phone
 * model line and the app build, never the user.
 */
object DeviceInfo {
    @Volatile
    private var oemVersionCache: String? = null

    val manufacturer: String get() = Build.MANUFACTURER.orEmpty()
    val brand: String get() = Build.BRAND.orEmpty()
    val model: String get() = Build.MODEL.orEmpty()
    val androidRelease: String get() = Build.VERSION.RELEASE.orEmpty()
    val sdk: Int get() = Build.VERSION.SDK_INT
    val buildIncremental: String get() = Build.VERSION.INCREMENTAL.orEmpty()

    /** MIUI / HyperOS version when the phone reports one, else "none". Read once, off the main thread. */
    val oemVersion: String get() = oemVersionCache ?: "unknown"

    fun appVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    } catch (t: Throwable) {
        "unknown"
    }

    fun appVersionCode(context: Context): Long = try {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
    } catch (t: Throwable) {
        -1L
    }

    /** Safe to call from any thread; spawns `getprop` at most a couple of times, once per process. */
    fun loadOemVersion() {
        if (oemVersionCache != null) return
        oemVersionCache = listOf("ro.mi.os.version.name", "ro.miui.ui.version.name", "ro.build.version.oplusrom", "ro.build.version.opporom")
            .firstNotNullOfOrNull { key -> readProp(key)?.takeIf { it.isNotBlank() }?.let { "$key=$it" } }
            ?.replace(Regex("[^A-Za-z0-9_.=-]"), "_")
            ?: "none"
    }

    private fun readProp(key: String): String? = try {
        val process = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
        process.inputStream.bufferedReader().use { it.readLine() }.also { process.destroy() }
    } catch (t: Throwable) {
        null
    }
}
