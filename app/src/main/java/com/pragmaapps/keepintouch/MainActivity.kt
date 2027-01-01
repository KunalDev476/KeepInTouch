package com.pragmaapps.keepintouch

import com.pragmaapps.keepintouch.ui.components.walkthrough.REMINDER_SCREEN_STEPS
import com.pragmaapps.keepintouch.ui.components.walkthrough.STEP_GO_SETTINGS
import com.pragmaapps.keepintouch.data.permissions.OptionalPermission
import com.pragmaapps.keepintouch.data.notification.TrackerOwner
import com.pragmaapps.keepintouch.data.notification.TrackerReason
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pragmaapps.keepintouch.data.logging.CrashReporter
import com.pragmaapps.keepintouch.data.notification.ContactsChangeObserver
import com.pragmaapps.keepintouch.data.notification.PhoneCallStateTracker
import com.pragmaapps.keepintouch.data.permissions.AppPermissions
import com.pragmaapps.keepintouch.data.prefs.OnboardingPreferences
import com.pragmaapps.keepintouch.data.permissions.CallScreeningSource
import com.pragmaapps.keepintouch.notification.ListenerRecovery
import com.pragmaapps.keepintouch.notification.RebindReason
import com.pragmaapps.keepintouch.data.logging.AppAnalytics
import com.pragmaapps.keepintouch.data.logging.Breadcrumb
import com.pragmaapps.keepintouch.data.logging.Breadcrumbs
import com.pragmaapps.keepintouch.domain.usecase.SyncContactsUseCase
import com.pragmaapps.keepintouch.ui.components.bottomFade
import com.pragmaapps.keepintouch.ui.navigation.BottomBarFadeHeight
import com.pragmaapps.keepintouch.ui.navigation.Destination
import com.pragmaapps.keepintouch.ui.navigation.ForegroundResetGate
import com.pragmaapps.keepintouch.ui.navigation.LocalBottomBarInset
import com.pragmaapps.keepintouch.ui.navigation.MissingPermissionsGate
import com.pragmaapps.keepintouch.ui.navigation.Transitions
import com.pragmaapps.keepintouch.debugtools.DebugTools
import com.pragmaapps.keepintouch.ui.screens.confirm.ConfirmScreen
import com.pragmaapps.keepintouch.ui.screens.contactdetail.ContactDetailScreen
import com.pragmaapps.keepintouch.ui.screens.onboarding.CallScreeningPermissionScreen
import com.pragmaapps.keepintouch.ui.screens.onboarding.MissingPermissionsScreen
import com.pragmaapps.keepintouch.ui.screens.onboarding.OnboardingScreen
import com.pragmaapps.keepintouch.ui.components.walkthrough.WalkthroughEnd
import com.pragmaapps.keepintouch.ui.components.walkthrough.WalkthroughHost
import com.pragmaapps.keepintouch.ui.components.walkthrough.WalkthroughOverlay
import com.pragmaapps.keepintouch.ui.components.walkthrough.WalkthroughState
import com.pragmaapps.keepintouch.ui.components.walkthrough.defaultWalkthroughSteps
import com.pragmaapps.keepintouch.ui.components.walkthrough.walkthroughTarget
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import com.pragmaapps.keepintouch.ui.components.walkthrough.EVENT_SCHEDULE_CREATED
import com.pragmaapps.keepintouch.ui.components.walkthrough.EVENT_SHEET_OPENED
import com.pragmaapps.keepintouch.ui.components.walkthrough.STEP_PICK_CONTACT
import com.pragmaapps.keepintouch.ui.components.walkthrough.TARGET_TAB_PREFIX
import com.pragmaapps.keepintouch.ui.components.walkthrough.routeEvent
import androidx.compose.runtime.collectAsState
import com.pragmaapps.keepintouch.ui.screens.people.PeopleScreen
import com.pragmaapps.keepintouch.ui.screens.reminders.RemindersScreen
import com.pragmaapps.keepintouch.ui.screens.schedule.ScheduleSheet
import com.pragmaapps.keepintouch.ui.screens.schedule.ScheduleSheetArgs
import com.pragmaapps.keepintouch.ui.screens.settings.SettingsScreen
import com.pragmaapps.keepintouch.ui.screens.today.TodayScreen
import com.pragmaapps.keepintouch.ui.theme.KeepInTouchTheme
import com.pragmaapps.keepintouch.ui.theme.Spacing
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

private const val ROUTE_ONBOARDING = "onboarding"
private const val ROUTE_CONFIRM = "confirm"
private const val ROUTE_REMINDERS = "reminders"
private const val ROUTE_CONTACT_DETAIL = "contact/{lookupKey}"
private fun contactDetailRoute(lookupKey: String) = "contact/$lookupKey"

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var onboardingPreferences: OnboardingPreferences

    // The listener service only ever calls ContactsChangeObserver.register() once, when it
    // (re)connects - if READ_CONTACTS gets granted while that service is already connected (the
    // common case: the user grants it from onboarding/Settings without restarting anything),
    // nothing re-triggers registration for the rest of that session. Re-attempting it on every
    // resume closes that gap - register() is a no-op if it's already registered, so this is safe
    // to call repeatedly.
    @Inject lateinit var contactsChangeObserver: ContactsChangeObserver

    // Same registration gap as contactsChangeObserver, for READ_PHONE_STATE.
    @Inject lateinit var phoneCallStateTracker: PhoneCallStateTracker

    @Inject lateinit var syncContacts: SyncContactsUseCase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val onboardingDone = onboardingPreferences.completed.value
        val isNewLaunch = savedInstanceState == null
        if (isNewLaunch) {
            Breadcrumbs.log(Breadcrumb.APP_OPENED, "onboarding_done" to onboardingDone)
        }
        MissingPermissionsGate.onActivityCreated(isNewLaunch = isNewLaunch) {
            val missing = AppPermissions.missing(this)
            val show = onboardingDone && missing.isNotEmpty()
            if (show) Breadcrumbs.log(Breadcrumb.MISSING_PERMISSIONS_SHOWN, "missing_count" to missing.size)
            show
        }
        // Existing users on phones outside DeviceVendor's verified list get the optional
        // call-screening page once, after any missing required permissions. New users get it as
        // onboarding's last page instead.
        if (isNewLaunch && onboardingDone && !onboardingPreferences.callScreeningOffered &&
            AppPermissions.shouldOfferCallScreening() &&
            !AppPermissions.isGranted(this, OptionalPermission.CALL_SCREENING)
        ) {
            Breadcrumbs.log(Breadcrumb.CALL_SCREENING_OFFERED, "source" to CallScreeningSource.STARTUP)
            MissingPermissionsGate.offerCallScreeningOnStartup()
        }
        setContent {
            KeepInTouchTheme {
                KeepInTouchRoot(
                    startAtOnboarding = !onboardingDone,
                    onboardingPreferences = onboardingPreferences,
                    onCallScreeningClosed = { source, granted ->
                        AppAnalytics.logCallScreeningOffer(source, granted)
                        Breadcrumbs.log(Breadcrumb.CALL_SCREENING_RESULT, "source" to source, "granted" to granted)
                        onboardingPreferences.markCallScreeningOffered()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        CrashReporter.refreshDeviceState()
        contactsChangeObserver.register()
        // Only makes sure tracking exists (READ_PHONE_STATE may have just been granted) - the
        // application owns it, and no Activity lifecycle callback ever unregisters it.
        phoneCallStateTracker.ensureRegistered(TrackerOwner.ACTIVITY, TrackerReason.ACTIVITY_RESUME)
        // Reopening the app is the moment to win back a listener the phone dropped (e.g. after the app was swiped away).
        ListenerRecovery.ensureConnected(this, RebindReason.ACTIVITY_RESUME)
        // Picks up contact renames made while the app was closed and the observer wasn't running
        // (e.g. the listener service isn't enabled), before any screen shows a stale name.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { syncContacts() }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun KeepInTouchRoot(
    startAtOnboarding: Boolean,
    onboardingPreferences: OnboardingPreferences,
    onCallScreeningClosed: (source: CallScreeningSource, granted: Boolean) -> Unit
) {
    val navController = rememberNavController()
    var scheduleSheetArgs by remember { mutableStateOf<ScheduleSheetArgs?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Bumped whenever a NEW schedule (not an edit) is created, regardless of which screen the
    // sheet was opened from - PeopleScreen watches this to jump to "Scheduled" with search
    // cleared, so the result of what you just did is immediately visible.
    var peopleResetSignal by remember { mutableIntStateOf(0) }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    // First-run feature tour. Skipping counts as done; Settings > Replay app tour resets it.
    val walkthroughCompleted by onboardingPreferences.walkthroughCompleted.collectAsState()
    val walkthrough = remember {
        WalkthroughState(
            defaultWalkthroughSteps(
                Destination.Today.route, Destination.People.route, Destination.Settings.route, ROUTE_REMINDERS,
                currentRoute = { navController.currentDestination?.route }
            )
        ) { end ->
            onboardingPreferences.markWalkthroughCompleted()
            Breadcrumbs.log(
                if (end == WalkthroughEnd.FINISHED) Breadcrumb.WALKTHROUGH_FINISHED else Breadcrumb.WALKTHROUGH_SKIPPED
            )
        }
    }
    val onTab = Destination.bottomBarDestinations.any { it.route == currentRoute }
    val permissionScreenUp = MissingPermissionsGate.showing || MissingPermissionsGate.showingCallScreening
    LaunchedEffect(walkthroughCompleted, onTab, permissionScreenUp) {
        if (!walkthroughCompleted && onTab && !permissionScreenUp && !walkthrough.active) {
            Breadcrumbs.log(Breadcrumb.WALKTHROUGH_STARTED)
            walkthrough.start()
        }
    }
    // Closing the schedule sheet mid-tour (without creating) drops back to "pick a contact". The short
    // wait lets a successful create advance the tour first, so it's never mistaken for a dismissal.
    val sheetClosed = scheduleSheetArgs == null
    LaunchedEffect(walkthrough.current?.id, sheetClosed) {
        if (walkthrough.current?.inSheet == true && sheetClosed) {
            delay(500)
            if (walkthrough.current?.inSheet == true && scheduleSheetArgs == null) walkthrough.jumpTo(STEP_PICK_CONTACT)
        }
    }
    // Leaving Reminders mid-tour (e.g. the reset to Today on return) goes back to "tap Settings".
    LaunchedEffect(currentRoute) {
        if (currentRoute != null && currentRoute != ROUTE_REMINDERS && walkthrough.current?.id in REMINDER_SCREEN_STEPS) {
            walkthrough.jumpTo(STEP_GO_SETTINGS)
        }
    }
    // Tab taps are the user's own; tell the tour which screen they landed on.
    LaunchedEffect(currentRoute, walkthrough.current?.id) {
        currentRoute?.let { walkthrough.notify(routeEvent(it)) }
    }

    // Reminders is reached from Settings but, unlike the other pushed detail screens (Confirm,
    // Contact Detail), keeps the tab bar visible - it's frequently revisited
    // alongside the main tabs rather than a one-off drill-down.
    val showBottomBar = currentRoute in Destination.bottomBarDestinations.map { it.route } || currentRoute == ROUTE_REMINDERS

    // Every fresh return to the app - Home/app-switcher away and back, screen off/on, another app
    // opened over this one - drops back to Today, discarding wherever else you were (People,
    // Settings, a pushed screen, or the schedule sheet). A self-triggered interruption (a runtime
    // permission dialog, or an Android Settings screen this app itself opened) causes a similar
    // stop/start pair but must NOT trigger this - see ForegroundResetGate, which whatever launched
    // that dialog/Settings screen calls right beforehand to suppress it once.
    //
    // Deliberately watching ProcessLifecycleOwner (the whole app's foreground state), not this
    // Activity's own lifecycle: Activity.onStop fires for reasons that aren't really "the user
    // left" - a config change recreating the Activity, or a same-process dialog/transition - and
    // reacting to those was flashing back to Today mid-interaction, effectively locking the tab
    // bar. ProcessLifecycleOwner only reports ON_STOP once nothing in the app has been visible for
    // a short debounce window, i.e. an actual departure and return.
    DisposableEffect(Unit) {
        var wasStopped = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> wasStopped = true
                Lifecycle.Event.ON_START -> {
                    if (wasStopped) {
                        wasStopped = false
                        val suppressed = ForegroundResetGate.consumeSuppress()
                        val onOnboarding = navController.currentDestination?.route == ROUTE_ONBOARDING
                        if (!suppressed && !onOnboarding) {
                            scheduleSheetArgs = null
                            navController.navigate(Destination.Today.route) {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                }
                else -> {}
            }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(observer)
        onDispose { ProcessLifecycleOwner.get().lifecycle.removeObserver(observer) }
    }

    WalkthroughHost(walkthrough) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                AppBottomBar(navController)
            }
        }
    ) { padding ->
        // With the bar showing, tab screens run to the bottom of the screen so their lists stay
        // visible around the island, and pad themselves using LocalBottomBarInset.
        val layoutDirection = LocalLayoutDirection.current
        val sidesAndTop = Modifier.padding(
            start = padding.calculateStartPadding(layoutDirection),
            top = padding.calculateTopPadding(),
            end = padding.calculateEndPadding(layoutDirection)
        )
        val bottom = if (showBottomBar) {
            Modifier.consumeWindowInsets(WindowInsets.navigationBars)
        } else {
            Modifier.navigationBarsPadding()
        }
        CompositionLocalProvider(LocalBottomBarInset provides padding.calculateBottomPadding() + BottomBarFadeHeight) {
            NavHost(
                navController = navController,
                startDestination = if (startAtOnboarding) ROUTE_ONBOARDING else Destination.Today.route,
                modifier = sidesAndTop.then(bottom)
            ) {
                composable(
                    ROUTE_ONBOARDING,
                    enterTransition = { fadeIn(androidx.compose.animation.core.tween(260)) },
                    exitTransition = { fadeOut(androidx.compose.animation.core.tween(260)) }
                ) {
                    OnboardingScreen(onDone = {
                        navController.navigate(Destination.Today.route) {
                            popUpTo(ROUTE_ONBOARDING) { inclusive = true }
                        }
                    })
                }
                composable(
                    Destination.Today.route,
                    enterTransition = { Transitions.tabEnter() },
                    exitTransition = { Transitions.tabExit() },
                    popEnterTransition = { Transitions.tabEnter() },
                    popExitTransition = { Transitions.tabExit() }
                ) {
                    TodayScreen(onOpenConfirm = { navController.navigate(ROUTE_CONFIRM) })
                }
                composable(
                    Destination.People.route,
                    enterTransition = { Transitions.tabEnter() },
                    exitTransition = { Transitions.tabExit() },
                    popEnterTransition = { Transitions.tabEnter() },
                    popExitTransition = { Transitions.tabExit() }
                ) {
                    PeopleScreen(
                        onScheduleContact = { lookupKey ->
                            scheduleSheetArgs = ScheduleSheetArgs.ForNewContact(lookupKey)
                            walkthrough.focusKey = lookupKey
                            walkthrough.notify(EVENT_SHEET_OPENED)
                        },
                        onOpenContact = { lookupKey -> navController.navigate(contactDetailRoute(lookupKey)) },
                        resetToScheduledSignal = peopleResetSignal
                    )
                }
                composable(
                    Destination.Settings.route,
                    enterTransition = { Transitions.tabEnter() },
                    exitTransition = { Transitions.tabExit() },
                    popEnterTransition = { Transitions.tabEnter() },
                    popExitTransition = { Transitions.tabExit() }
                ) {
                    SettingsScreen(
                        onReplayTour = { onboardingPreferences.resetWalkthrough() },
                        onOpenReminders = { navController.navigate(ROUTE_REMINDERS) },
                        onOpenDebug = { navController.navigate(DebugTools.ROUTE_DEBUG) }
                    )
                }
                // Only does anything in a debug build; the release source set's version adds nothing.
                DebugTools.addRoutes(this, navController)
                composable(
                    ROUTE_REMINDERS,
                    enterTransition = { Transitions.pushEnter() },
                    exitTransition = { Transitions.pushExit() },
                    popEnterTransition = { Transitions.popEnter() },
                    popExitTransition = { Transitions.popExit() }
                ) {
                    RemindersScreen(onBack = { navController.popBackStack() })
                }
                composable(
                    ROUTE_CONFIRM,
                    enterTransition = { Transitions.pushEnter() },
                    exitTransition = { Transitions.pushExit() },
                    popEnterTransition = { Transitions.popEnter() },
                    popExitTransition = { Transitions.popExit() }
                ) {
                    ConfirmScreen(
                        onBack = { navController.popBackStack() }
                    )
                }
                composable(
                    route = ROUTE_CONTACT_DETAIL,
                    arguments = listOf(navArgument("lookupKey") { type = NavType.StringType }),
                    enterTransition = { Transitions.pushEnter() },
                    exitTransition = { Transitions.pushExit() },
                    popEnterTransition = { Transitions.popEnter() },
                    popExitTransition = { Transitions.popExit() }
                ) { entry ->
                    val lookupKey = entry.arguments?.getString("lookupKey").orEmpty()
                    ContactDetailScreen(
                        lookupKey = lookupKey,
                        onBack = { navController.popBackStack() },
                        onEditSchedule = { scheduleId -> scheduleSheetArgs = ScheduleSheetArgs.ForExistingSchedule(scheduleId) }
                    )
                }
            }
        }
    }
    }

    // Inside the tour host too: the sheet is its own window, and its tour overlay finds the tour through this.
    WalkthroughHost(walkthrough) {
        scheduleSheetArgs?.let { args ->
            ScheduleSheet(
                args = args,
                sheetState = sheetState,
                onDismiss = { scheduleSheetArgs = null },
                onScheduleCreated = {
                    peopleResetSignal++
                    walkthrough.notify(EVENT_SCHEDULE_CREATED)
                    navController.navigate(Destination.People.route) {
                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            )
        }
    }

    // Over the app rather than a nav route, so it also shows when Android restores a saved back
    // stack, and the return-to-Today reset above can't dislodge it on the way back from Settings.
    AnimatedVisibility(
        visible = MissingPermissionsGate.showing,
        exit = fadeOut(tween(260))
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.systemBarsPadding()) {
                MissingPermissionsScreen(
                    onDone = {
                        MissingPermissionsGate.dismiss()
                        if (navController.currentDestination?.route != Destination.Today.route) {
                            navController.navigate(Destination.Today.route) {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                )
            }
        }
    }

    // The optional call-screening screen: once at startup on unverified phones, or via
    // MissingPermissionsGate.showCallScreening()
    // (from Settings, or from code). Over the app for the same reasons as the screen above.
    AnimatedVisibility(
        visible = MissingPermissionsGate.showingCallScreening,
        // Same push/pop motion as every other stacked screen (Transitions.push*/pop*), instead of
        // AnimatedVisibility's default expand-from-the-top-left.
        enter = Transitions.pushEnter(),
        exit = Transitions.popExit()
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.systemBarsPadding()) {
                CallScreeningPermissionScreen(onDone = { granted ->
                    onCallScreeningClosed(MissingPermissionsGate.callScreeningSource, granted)
                    MissingPermissionsGate.dismissCallScreening()
                })
            }
        }
    }

    // Topmost, above the permission screens too (the tour only starts once none is showing).
    WalkthroughOverlay(walkthrough)
}

private val BottomNavMotion = tween<androidx.compose.ui.unit.Dp>(durationMillis = 260, easing = FastOutSlowInEasing)

/**
 * A floating, fully-rounded "island" bar - inset with margin on every side rather than spanning
 * edge to edge - with a single capsule indicator that SLIDES between tabs rather than each item
 * fading its own indicator in independently. Since all three tabs are equal-weight, the
 * indicator's target position/width is just an even fraction of the bar's own measured width (via
 * BoxWithConstraints), so no per-item position tracking is needed.
 *
 * Every motion here is a plain eased [tween], deliberately NOT a bouncy spring: a spring
 * overshoots past its target and settles back, which over a short tab-to-tab travel distance reads
 * as the indicator wobbling left-right instead of just arriving - a tween reaches its target once
 * and stops.
 */
@Composable
private fun AppBottomBar(navController: NavHostController) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val selectedIndex = Destination.bottomBarDestinations
        .indexOfFirst { it.route == currentRoute }
        .coerceAtLeast(0)

    Box(
        Modifier
            .fillMaxWidth()
            .bottomFade(MaterialTheme.colorScheme.background, BottomBarFadeHeight)
            .navigationBarsPadding()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 4.dp,
            shadowElevation = 8.dp,
            shape = RoundedCornerShape(28.dp)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.sm, vertical = Spacing.xs)
                    .height(60.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                val itemWidth = maxWidth / Destination.bottomBarDestinations.size
                val indicatorInset = Spacing.xs
                val indicatorOffset by animateDpAsState(
                    targetValue = itemWidth * selectedIndex + indicatorInset,
                    animationSpec = BottomNavMotion,
                    label = "bottomNavIndicatorX"
                )

                Box(
                    Modifier
                        .offset(x = indicatorOffset)
                        .width(itemWidth - indicatorInset * 2)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(20.dp))
                )

                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    Destination.bottomBarDestinations.forEachIndexed { index, destination ->
                        BottomNavItem(
                            destination = destination,
                            selected = index == selectedIndex,
                            modifier = Modifier.weight(1f).walkthroughTarget(TARGET_TAB_PREFIX + destination.route),
                            onClick = {
                                navController.navigate(destination.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    destination: Destination,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconScale by animateFloatAsState(
        targetValue = if (selected) 1f else 0.94f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "bottomNavIconScale"
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = tween(200),
        label = "bottomNavContentColor"
    )

    Column(
        modifier = modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(vertical = Spacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Icon(
            if (selected) destination.selectedIcon else destination.unselectedIcon,
            contentDescription = destination.label,
            tint = contentColor,
            modifier = Modifier.scale(iconScale)
        )
        Text(
            destination.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = contentColor
        )
    }
}
