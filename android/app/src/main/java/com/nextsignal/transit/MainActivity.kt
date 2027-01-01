package com.nextsignal.transit

import android.Manifest
import android.animation.ValueAnimator
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    private var active by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state: SignalState = viewModel()
            val systemDark = isSystemInDarkTheme()
            val dark = when (state.preferences.theme.lowercase()) {
                "dark" -> true
                "light" -> false
                else -> systemDark
            }
            LaunchedEffect(active) { state.setForeground(active) }
            LaunchedEffect(dark) {
                val bars = if (dark) SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                else SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            MaterialTheme(colorScheme = if (dark) signalDark else signalLight) {
                CompositionLocalProvider(LocalTwelveHourClock provides (state.preferences.timeFormat == "12-hour")) {
                    if (!state.onboarded) {
                        BackHandler { state.completeOnboarding() }
                        OnboardingScreen(
                            stationQuery = state.stationQuery,
                            stationMatches = state.stationMatches,
                            selectedStation = state.onboardingHome ?: state.station.takeIf { it.id.isNotEmpty() },
                            selectedHome = state.onboardingHome,
                            workQuery = state.destinationQuery,
                            workMatches = state.destinationMatches,
                            selectedWork = state.onboardingWork,
                            step = state.onboardingStep,
                            onStepChange = state::updateOnboardingStep,
                            onHomeQueryChange = { state.query(SignalState.Lookup.STATION, it) },
                            onClearHomeQuery = { state.clearQuery(SignalState.Lookup.STATION) },
                            onSelectHome = {
                                state.updateOnboardingHome(it)
                                state.select(SignalState.Lookup.STATION, it)
                            },
                            onWorkQueryChange = { state.query(SignalState.Lookup.DESTINATION, it) },
                            onClearWorkQuery = { state.clearQuery(SignalState.Lookup.DESTINATION) },
                            onSelectWork = {
                                state.updateOnboardingWork(it)
                                state.select(SignalState.Lookup.DESTINATION, it)
                            },
                            onComplete = { home, work ->
                                if (home != null) {
                                    state.setHomeAndWork(home, work)
                                }
                                state.completeOnboarding()
                            },
                        )
                    } else {
                        SignalApp(state = state, isDark = dark)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        active = true
    }

    override fun onStop() {
        active = false
        super.onStop()
    }
}

@Composable
private fun SignalApp(state: SignalState, isDark: Boolean) {
    val context = LocalContext.current
    val nearbyPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissions ->
        val granted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) state.findNearby() else state.locationDenied()
    }
    val snackbar = remember { SnackbarHostState() }
    val message = state.message
    LaunchedEffect(message) {
        if (message != null) {
            snackbar.showSnackbar(message)
            state.dismissMessage()
        }
    }
    BackHandler(state.canGoBack) { state.back() }

    val animatorsEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val saveableStateHolder = rememberSaveableStateHolder()
    val savedTripAlerts = state.alertsForSavedTrips()
    val savedTripAlertIds = remember(savedTripAlerts) { savedTripAlerts.map { it.id }.toSet() }
    val saveCurrentCommute: () -> Unit = {
        val o = state.origin
        val d = state.destination
        if (o != null && d != null) {
            val fromLabel = cleanRiderLabel(o.name.substringBefore(','), "Origin")
            val toLabel = cleanRiderLabel(d.name.substringBefore(','), "Destination")
            state.addCommute("$fromLabel > $toLabel", o, d)
        }
    }
    val headerTitle = when (state.page) {
        NextScreen.DEPARTURES -> "Next Signal"
        NextScreen.PLAN -> "Plan a trip"
        NextScreen.RESULTS -> "Compare journeys"
        NextScreen.LIVE -> if (state.trackedJourney != null) "Service details" else "Live map"
        NextScreen.SERVICE -> if ((state.service?.legs?.count { it.mode != "walk" } ?: 0) > 1) "Journey details" else "Service details"
        NextScreen.SAVED -> "Saved"
        NextScreen.TIMETABLE -> "Timetable"
        NextScreen.ALERTS -> "Service alerts"
        NextScreen.SETTINGS -> "Settings"
        NextScreen.ABOUT -> "About Next Signal"
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Box(Modifier.statusBarsPadding()) {
                    SignalHeader(
                        title = headerTitle,
                        onBack = if (state.canGoBack) state::back else null,
                        onAlerts = if (state.page == NextScreen.ALERTS) null else { { state.open(NextScreen.ALERTS) } },
                        onSettings = if (state.page == NextScreen.SETTINGS) null else { { state.open(NextScreen.SETTINGS) } },
                    )
                }
            }
        },
        bottomBar = {
            Column {
                if (state.isDemo) {
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        Text(
                            "Demo data · Sydney time",
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                SignalBottomBar(state.selectedTab, state::tab)
            }
        },
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
            AnimatedContent(
                targetState = state.page,
                transitionSpec = {
                    if (!animatorsEnabled) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        (fadeIn(tween(200)) + slideInVertically(tween(200)) { it / 28 })
                            .togetherWith(fadeOut(tween(150)))
                    }
                },
                label = "screen-transition",
            ) { currentPage ->
                saveableStateHolder.SaveableStateProvider(currentPage) {
                    when (currentPage) {
                        NextScreen.DEPARTURES -> DeparturesScreen(
                            station = state.station,
                            departures = state.departures,
                            nearbyBusDepartures = state.nearbyBusDepartures,
                            savedCommutes = state.savedCommutes,
                            onOpenCommute = state::openCommute,
                            onRemoveCommute = state::removeCommute,
                            onAddCommute = { state.tab(NextScreen.PLAN) },
                            onOpenLiveMap = { state.tab(NextScreen.LIVE) },
                            onOpenAlerts = { state.open(NextScreen.ALERTS) },
                            alertCount = state.alerts.size,
                            query = state.stationQuery,
                            matches = state.stationMatches,
                            onQueryChange = { state.query(SignalState.Lookup.STATION, it) },
                            onClearQuery = { state.clearQuery(SignalState.Lookup.STATION) },
                            onSelectStop = { state.select(SignalState.Lookup.STATION, it) },
                            onOpenTimetable = { state.showTimetable() },
                            onOpenJourney = state::details,
                            onTrackJourney = state::track,
                            isLoading = state.departuresLoading,
                            error = state.departuresError,
                            nearby = state.nearbyMatches,
                            nearbyLoading = state.nearbyLoading,
                            onNearby = {
                                val hasFine = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                val hasCoarse = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                                if (hasFine || hasCoarse) {
                                    state.findNearby()
                                } else {
                                    nearbyPermissions.launch(
                                        arrayOf(
                                            Manifest.permission.ACCESS_FINE_LOCATION,
                                            Manifest.permission.ACCESS_COARSE_LOCATION,
                                        ),
                                    )
                                }
                            },
                            onRetry = state::retryDepartures,
                            onOpenSaved = { state.tab(NextScreen.SAVED) },
                            departuresFromCache = state.departuresFromCache,
                            lastFetchedAt = state.lastDeparturesFetchedAt,
                            homeStation = state.homeStation,
                            onReturnToHome = state::returnToHomeStation,
                            nearbyLocationInfo = state.nearbyLocationInfo,
                            onRequestPreciseLocation = {
                                nearbyPermissions.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION,
                                    ),
                                )
                            },
                            savedTripAlerts = savedTripAlerts,
                        )
                        NextScreen.PLAN -> PlannerScreen(
                            origin = state.origin,
                            destination = state.destination,
                            originQuery = state.originQuery,
                            destinationQuery = state.destinationQuery,
                            originMatches = state.originMatches,
                            destinationMatches = state.destinationMatches,
                            onOriginQueryChange = { state.query(SignalState.Lookup.ORIGIN, it) },
                            onClearOriginQuery = { state.clearQuery(SignalState.Lookup.ORIGIN) },
                            onDestinationQueryChange = { state.query(SignalState.Lookup.DESTINATION, it) },
                            onClearDestinationQuery = { state.clearQuery(SignalState.Lookup.DESTINATION) },
                            onSelectOrigin = { state.select(SignalState.Lookup.ORIGIN, it) },
                            onSelectDestination = { state.select(SignalState.Lookup.DESTINATION, it) },
                            onSwap = state::swap,
                            onPlan = { state.plan() },
                            isLoading = state.journeyLoading,
                            error = state.journeyError,
                            departureDate = state.departureDate,
                            departureTime = state.departureTime,
                            arriveBy = state.arriveBy,
                            onScheduleChange = state::schedule,
                            onSeftonLive = { state.trackSeftonShortcut() },
                            isCommuteSaved = state.isCommuteSaved(state.origin, state.destination),
                            onSaveCommute = saveCurrentCommute,
                        )
                        NextScreen.RESULTS -> {
                            val origin = state.origin
                            val destination = state.destination
                            if (origin != null && destination != null) {
                                JourneyResultsScreen(
                                    origin = origin,
                                    destination = destination,
                                    journeys = state.journeyResults,
                                    isLoading = state.journeyLoading,
                                    error = state.journeyError,
                                    onOpenJourney = state::details,
                                    onTrackJourney = state::track,
                                    onEdit = state::back,
                                    onRetry = state::retryJourneys,
                                    isCommuteSaved = state.isCommuteSaved(origin, destination),
                                    onSaveCommute = saveCurrentCommute,
                                )
                            }
                        }
                        NextScreen.LIVE -> if (state.trackedJourney == null && !state.overviewEnabled) {
                            Column(
                                Modifier.fillMaxSize().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text("Live map", style = MaterialTheme.typography.headlineMedium)
                                Text(
                                    "Select a departure or planned trip to follow its vehicle on the map and track upcoming stops.",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(onClick = { state.tab(NextScreen.DEPARTURES) }) { Text("Find a departure") }
                                OutlinedButton(onClick = state::enableOverview) { Text("Browse Sydney vehicles") }
                            }
                        } else Column(Modifier.fillMaxSize()) {
                            state.vehicleError?.let {
                                Text(
                                    it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                                )
                            }
                            LiveMapScreen(
                                journey = state.trackedJourney,
                                vehicles = state.vehicleSnapshot.vehicles,
                                selected = state.selectedVehicle,
                                filter = state.vehicleFilter,
                                onFilterChange = state::filter,
                                onVehicleSelect = state::choose,
                                onTimetable = { state.showTimetable(state.trackedJourney?.calls?.firstOrNull()?.stop ?: state.station) },
                                isDemo = state.isDemo,
                                modifier = Modifier.weight(1f),
                                isDark = isDark,
                                focusedVehicle = state.focusedVehicle,
                                onClearFocus = state::clearVehicleFocus,
                                nearbyStops = state.nearbyMatches,
                                currentStation = state.station.takeIf { it.id.isNotBlank() },
                                onCameraIdle = state::onMapCameraIdle,
                                mapViewport = state.mapViewport,
                                snapshotFetchedAt = state.vehicleSnapshot.fetchedAt,
                                unavailableFeeds = state.unavailableFeeds,
                                vehicleError = state.vehicleError,
                                onRetryVehicles = state::retryVehicles,
                                onStopTracking = state::enableOverview,
                                onDiagramModeChange = state::setDiagramMode,
                                enrichmentError = state.enrichmentError,
                                serviceLastRefreshedAt = state.serviceLastRefreshedAt,
                                serviceRefreshError = state.serviceRefreshError,
                            )
                        }
                        NextScreen.SERVICE -> state.service?.let { current ->
                            ServiceDetailsScreen(
                                journey = current,
                                isSaved = state.isFavorite(current),
                                onTrack = { state.track(current) },
                                onSave = { state.favorite(current) },
                                lastRefreshedAt = state.serviceLastRefreshedAt,
                                refreshError = state.serviceRefreshError,
                            )
                        }
                        NextScreen.SAVED -> SavedScreen(
                            timetables = state.savedTimetables,
                            journeys = state.favorites,
                            onOpenTimetable = state::reopenTimetable,
                            onOpenJourney = state::openFavorite,
                            onRemoveTimetable = state::removeTimetable,
                            onRemoveJourney = state::favorite,
                        )
                        NextScreen.TIMETABLE -> Column(Modifier.fillMaxSize()) {
                            if (state.timetable.completeness == "capped") {
                                Text(
                                    "This timetable may omit later departures.",
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(Modifier.weight(1f)) {
                                TimetableScreen(
                                    timetable = state.timetable,
                                    isLoading = state.timetableLoading,
                                    error = state.timetableError,
                                    onSelectDate = state::loadTimetable,
                                    onOpenJourney = state::details,
                                    onSave = { state.saveTimetable(state.timetable) },
                                    onBack = state::back,
                                    isOffline = state.timetableOffline,
                                    onLoadLater = state::loadMoreTimetable,
                                    onLoadEarlier = state::loadEarlierTimetable,
                                    loadingMore = state.timetableLoadingMore,
                                )
                            }
                        }
                        NextScreen.ALERTS -> AlertsScreen(
                            alerts = state.alerts,
                            isLoading = state.alertsLoading,
                            onRefresh = state::refreshAlerts,
                            onBack = state::back,
                            error = state.alertsError,
                            savedTripAlertIds = savedTripAlertIds,
                        )
                        NextScreen.SETTINGS -> SettingsScreen(
                            preferences = state.preferences,
                            onPreferencesChange = state::savePreferences,
                            onAbout = { state.open(NextScreen.ABOUT) },
                            onSaved = { state.open(NextScreen.SAVED) },
                            onReplayOnboarding = state::reopenOnboarding,
                        )
                        NextScreen.ABOUT -> AboutScreen(state::back)
                    }
                }
            }
        }
    }
}

private val signalLight = lightColorScheme(
    primary = Color(0xFF121417),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5E5E1),
    onPrimaryContainer = Color(0xFF121417),
    secondary = Color(0xFF4E5560),
    secondaryContainer = Color(0xFFEFEFEC),
    onSecondaryContainer = Color(0xFF121417),
    background = Color(0xFFF6F6F4),
    surface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEFEFEC),
    surfaceContainerLow = Color(0xFFEFEFEC),
    surfaceVariant = Color(0xFFE5E5E1),
    onBackground = Color(0xFF121417),
    onSurface = Color(0xFF121417),
    onSurfaceVariant = Color(0xFF4E5560),
    outline = Color(0xFF8A919C),
    outlineVariant = Color(0xFFDFDFDB),
    error = Color(0xFFC22D2D),
    errorContainer = Color(0xFFFDEAEA),
    onErrorContainer = Color(0xFF7D1B1B),
)

private val signalDark = darkColorScheme(
    primary = Color(0xFFF2F3F5),
    onPrimary = Color(0xFF0E0F11),
    primaryContainer = Color(0xFF25282E),
    onPrimaryContainer = Color(0xFFF2F3F5),
    secondary = Color(0xFFA9AFB8),
    secondaryContainer = Color(0xFF25282E),
    onSecondaryContainer = Color(0xFFF2F3F5),
    background = Color(0xFF0E0F11),
    surface = Color(0xFF16171A),
    surfaceContainer = Color(0xFF1D1F23),
    surfaceContainerLow = Color(0xFF121316),
    surfaceVariant = Color(0xFF25282E),
    onBackground = Color(0xFFF2F3F5),
    onSurface = Color(0xFFF2F3F5),
    onSurfaceVariant = Color(0xFFA9AFB8),
    outline = Color(0xFF6B7280),
    outlineVariant = Color(0xFF2A2D34),
    error = Color(0xFFEF6A5B),
    errorContainer = Color(0xFF3E1E1B),
    onErrorContainer = Color(0xFFFFD6D1),
)
