package com.pragmaapps.keepintouch.debugtools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import com.pragmaapps.keepintouch.BuildConfig
import com.pragmaapps.keepintouch.ui.navigation.Transitions
import com.pragmaapps.keepintouch.ui.theme.Spacing

/**
 * Debug tools: a "Debugging" section in Settings that opens diagnostic export and test-case
 * screens. Visibility is controlled solely by the `enableDebugTools` flag at the top of
 * app/build.gradle.kts (-> BuildConfig.DEBUG_TOOLS), not by the Android debug/release variant.
 * With the flag false every entry point below is dead code and R8 removes the screens.
 */
object DebugTools {
    const val enabled = BuildConfig.DEBUG_TOOLS
    const val ROUTE_DEBUG = "debug"
    const val ROUTE_TESTS = "debug/tests"
    const val ROUTE_FIREBASE = "debug/tests/firebase"
    const val ROUTE_SCENARIOS = "debug/tests/scenarios"

    fun addRoutes(builder: NavGraphBuilder, navController: NavHostController) = with(builder) {
        if (!enabled) return@with
        fun NavGraphBuilder.push(route: String, content: @Composable () -> Unit) = composable(
            route,
            enterTransition = { Transitions.pushEnter() },
            exitTransition = { Transitions.pushExit() },
            popEnterTransition = { Transitions.popEnter() },
            popExitTransition = { Transitions.popExit() }
        ) { content() }

        push(ROUTE_DEBUG) {
            DebugScreen(onBack = { navController.popBackStack() }, onOpenTests = { navController.navigate(ROUTE_TESTS) })
        }
        push(ROUTE_TESTS) {
            TestCasesScreen(
                onBack = { navController.popBackStack() },
                onOpenFirebase = { navController.navigate(ROUTE_FIREBASE) },
                onOpenScenarios = { navController.navigate(ROUTE_SCENARIOS) }
            )
        }
        push(ROUTE_FIREBASE) { FirebaseTestsScreen(onBack = { navController.popBackStack() }) }
        push(ROUTE_SCENARIOS) { ScenariosScreen(onBack = { navController.popBackStack() }) }
    }

    @Composable
    fun SettingsSection(onOpen: () -> Unit) {
        Column(Modifier.padding(top = Spacing.md)) {
            Text(
                "Debugging",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = Spacing.sm)
            )
            Card(Modifier.fillMaxWidth().padding(bottom = Spacing.sm).clickable(onClick = onOpen)) {
                Row(
                    Modifier.padding(Spacing.md).fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text("Diagnostics and test cases", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Debug tools enabled: export the call-detection journal, run Firebase tests",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }
        }
    }
}
