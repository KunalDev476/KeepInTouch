package com.pragmaapps.keepintouch

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source-level guards for requirements that must never regress: no manufacturer/brand popup in any
 * production code, no READ_CALL_LOG, and debug tools confined to the debugtools package.
 */
class ReleaseGuardsTest {
    private val moduleDir: File = listOf(File("."), File("app")).first { File(it, "src/main").isDirectory }

    private fun sources(vararg sets: String): List<File> = sets.flatMap { set ->
        File(moduleDir, "src/$set").walkTopDown().filter { it.isFile && it.extension in setOf("kt", "xml") }.toList()
    }

    @Test
    fun `no manufacturer or brand popup exists in production code`() {
        val production = sources("main", "release")
        assertTrue(production.isNotEmpty())
        val offenders = production.filter { f ->
            val text = f.readText()
            "VendorDebugBanner" in text || "\"Maker: " in text || "\"Brand: " in text || "Show call screening:" in text
        }
        assertTrue("old vendor popup code found in: $offenders", offenders.isEmpty())
    }

    @Test
    fun `the vendor is only ever read for internal diagnostics not shown`() {
        // DeviceVendor.maker / .brand may feed crash keys and the exported report, never a Text() in main UI.
        val uiOffenders = sources("main").filter { it.path.contains("/ui/") || it.name == "MainActivity.kt" }
            .filter { Regex("""DeviceVendor\.(maker|brand)""").containsMatchIn(it.readText()) }
        assertTrue("UI code reads the device maker/brand: $uiOffenders", uiOffenders.isEmpty())
    }

    @Test
    fun `READ_CALL_LOG is not declared`() {
        val manifest = File(moduleDir, "src/main/AndroidManifest.xml").readText()
        val declared = Regex("""<uses-permission[^>]*READ_CALL_LOG""").containsMatchIn(manifest)
        assertFalse("READ_CALL_LOG must never be declared", declared)
    }

    @Test
    fun `only the allowed permissions are declared`() {
        val manifest = File(moduleDir, "src/main/AndroidManifest.xml").readText()
        val declared = Regex("""<uses-permission[^>]*android:name="([^"]+)"[^>]*/>""").findAll(manifest)
            .map { it.groupValues[1] }.filterNot { it == "com.google.android.gms.permission.AD_ID" }.toSet()
        val allowed = setOf(
            "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.POST_NOTIFICATIONS",
            "android.permission.SCHEDULE_EXACT_ALARM", "android.permission.RECEIVE_BOOT_COMPLETED", "android.permission.READ_PHONE_STATE"
        )
        assertTrue("unexpected permissions: ${declared - allowed}", (declared - allowed).isEmpty())
    }

    @Test
    fun `debug tool code is confined to the debugtools package and gated by the build flag`() {
        val leaked = sources("main").filter { !it.path.contains("/debugtools/") }
            .filter { "FirebaseTestNonFatal" in it.readText() || "Trigger test crash" in it.readText() || "Export to Downloads" in it.readText() }
        assertTrue("debug-only code leaked outside debugtools: $leaked", leaked.isEmpty())
        val tools = File(moduleDir, "src/main/java/com/pragmaapps/keepintouch/debugtools/DebugTools.kt").readText()
        assertTrue("enabled must come from the build flag", "BuildConfig.DEBUG_TOOLS" in tools)
        val gradle = File(moduleDir, "build.gradle.kts").readText()
        assertTrue("flag must feed BuildConfig", Regex("""buildConfigField\("boolean", "DEBUG_TOOLS", enableDebugTools""").containsMatchIn(gradle))
    }

    @Test
    fun `the call-detection chain never writes a name number or notification text to the journal or crash reports`() {
        // Diagnostics use Diag.log, whose values are restricted to enums and numbers. No call site in the
        // detection chain may hand it free text: ban string templates inside Diag.log(...) argument lists.
        val chain = sources("main").filter { it.path.contains("/data/notification/") || it.path.contains("/notification/") || it.path.contains("/domain/usecase/") }
        val offenders = chain.filter { f ->
            Regex("""Diag\.log\([^)]*"\$\{""").containsMatchIn(f.readText()) || Regex("""Diag\.log\([^)]*notificationName""").containsMatchIn(f.readText())
        }
        assertTrue("Diag.log called with free text in: $offenders", offenders.isEmpty())
    }
}
