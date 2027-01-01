package com.nextsignal.transit

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class NextScreen { DEPARTURES, PLAN, RESULTS, LIVE, SERVICE, SAVED, TIMETABLE, ALERTS, SETTINGS, ABOUT }

data class MapViewport(
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val zoom: Double,
) {
    val centerLat: Double get() = (minLat + maxLat) / 2.0
    val centerLon: Double get() = (minLon + maxLon) / 2.0
}

private val central = Stop(
    id = "200060",
    name = "Central Station, Sydney",
    lat = -33.8830,
    lon = 151.2068,
    mode = VehicleMode.TRAIN,
    modes = listOf(VehicleMode.TRAIN, VehicleMode.METRO, VehicleMode.LIGHT_RAIL, VehicleMode.BUS),
    isHub = true,
)
private val sefton = Stop("216210", "Sefton", -33.8852, 151.0105, mode = VehicleMode.TRAIN, modes = listOf(VehicleMode.TRAIN), isHub = true)
private val KNOWN_STATION_COORDS = mapOf(
    "216210" to (-33.8852 to 151.0105), // Sefton
    "200060" to (-33.8830 to 151.2068), // Central
    "215020" to (-33.8170 to 151.0040), // Parramatta
    "214110" to (-33.8640 to 151.0444), // Lidcombe
    "206710" to (-33.7970 to 151.1810), // Chatswood
    "213510" to (-33.8710 to 151.0940), // Strathfield
    "214810" to (-33.7686 to 150.9082), // Blacktown
    "200020" to (-33.8614 to 151.2108), // Circular Quay
    "10102027" to (-33.8007 to 151.2850), // Manly Wharf
)
private val primaryScreens = setOf(NextScreen.DEPARTURES, NextScreen.PLAN, NextScreen.LIVE, NextScreen.SAVED)

private const val DEPARTURES_POLL_MS = 30_000L
private const val DEPARTURES_COOLDOWN_MS = 15_000L
private const val VEHICLES_POLL_MS = 15_000L
private const val VEHICLES_COOLDOWN_MS = 10_000L
private const val SERVICE_REFRESH_MS = 30_000L
private const val TRACKED_EXPIRY_MS = 30 * 60_000L
private const val ALERTS_TTL_MS = 60_000L
private const val NEARBY_BUS_COOLDOWN_MS = 300_000L
private const val CAMERA_IDLE_DEBOUNCE_MS = 500L
private const val VIEWPORT_PAD_FACTOR = 1.25
private const val DEFAULT_VEHICLE_LIMIT = 120
private const val DIAGRAM_TRAIN_LIMIT = 200
private const val DIAGRAM_METRO_LIMIT = 50
private const val DEFAULT_SYDNEY_MIN_LAT = -34.3
private const val DEFAULT_SYDNEY_MAX_LAT = -33.4
private const val DEFAULT_SYDNEY_MIN_LON = 150.5
private const val DEFAULT_SYDNEY_MAX_LON = 151.5
private const val MAX_TRACKED_CACHE_KEYS = 50
private const val BUS_ENRICH_MAX_DISTANCE_METERS = 80_000.0
private const val NEARBY_AUTO_SELECT_MAX_AGE_MS = 60_000L

private val SYDNEY_ZONE = ZoneId.of("Australia/Sydney")
private val SYDNEY_TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val SYDNEY_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)
private fun sydneyDate() = LocalDate.now(SYDNEY_ZONE).toString()
private fun sydneyNowHm() = LocalTime.now(SYDNEY_ZONE).format(SYDNEY_TIME_FORMAT)

class SignalState(application: Application) : AndroidViewModel(application) {
    private val repository = SignalRepository(application)
    val isDemo = repository.isDemo

    var page by mutableStateOf(NextScreen.DEPARTURES)
        private set
    var selectedTab by mutableStateOf(NextScreen.DEPARTURES)
        private set
    var canGoBack by mutableStateOf(false)
        private set
    private val backStack = ArrayDeque<Pair<NextScreen, NextScreen>>()
    private var foreground = false
    private var positionPoll: Job? = null
    private var departurePoll: Job? = null
    private var serviceRefreshJob: Job? = null
    private var favoriteRefreshJob: Job? = null
    private var journeyJob: Job? = null
    private var timetableJob: Job? = null
    private var alertsJob: Job? = null
    private var nearbyBusJob: Job? = null
    private var nearbyBusStationId: String? = null
    private var enrichJob: Job? = null
    private var prefetchJob: Job? = null
    private var cameraIdleJob: Job? = null
    private val lookupJobs = mutableMapOf<Lookup, Job>()

    private var lastDeparturesStationId: String? = null
    private var forceNextDepartures: Boolean = false

    private var lastVehiclesFetchedAtMs: Long = 0L
    private var lastVehiclesMode: VehicleMode? = null
    private var lastVehiclesTripId: String? = null
    private var lastVehiclesFocusedKey: String? = null
    private var lastVehiclesDiagramMode: Boolean = false
    private var lastVisibleViewport: MapViewport? = null
    private var lastFetchedPaddedViewport: MapViewport? = null
    private var forceNextVehicles: Boolean = false
    private var preFocusViewport: MapViewport? = null

    private var lastAlertsFetchedAt: Long = 0L
    private val nearbyBusAttemptedAt = mutableMapOf<String, Long>()
    private val enrichedJourneys = object : LinkedHashMap<String, Journey>(MAX_TRACKED_CACHE_KEYS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Journey>?): Boolean =
            size > MAX_TRACKED_CACHE_KEYS
    }

    enum class Lookup { STATION, ORIGIN, DESTINATION }

    var onboarded by mutableStateOf(repository.isOnboarded())
        private set
    var homeStation by mutableStateOf<Stop?>(repository.homeStation())
        private set
    var onboardingStep by mutableIntStateOf(0)
    var onboardingHome by mutableStateOf<Stop?>(null)
    var onboardingWork by mutableStateOf<Stop?>(repository.workStation())

    var alerts by mutableStateOf<List<ServiceAlert>>(emptyList())
        private set
    var alertsLoading by mutableStateOf(false)
        private set
    var alertsError by mutableStateOf<String?>(null)
        private set
    var nearbyBusDepartures by mutableStateOf<List<Journey>>(emptyList())
        private set

    var station by mutableStateOf(resolveInitialStation(repository.homeStation(), repository.lastStation(), central))
        private set
    var stationQuery by mutableStateOf("")
        private set
    var stationMatches by mutableStateOf(emptyList<Stop>())
        private set
    var departures by mutableStateOf(emptyList<Journey>())
        private set
    var departuresFromCache by mutableStateOf(false)
        private set
    var lastDeparturesFetchedAt by mutableStateOf<Long?>(null)
        private set
    var nearbyMatches by mutableStateOf(emptyList<Stop>())
        private set
    var nearbyLocationInfo by mutableStateOf<NearbyLocationResult?>(null)
        private set
    var nearbyLoading by mutableStateOf(false)
        private set
    var overviewEnabled by mutableStateOf(false)
        private set
    private var _diagramMode by mutableStateOf(false)
    val diagramMode: Boolean get() = _diagramMode
    var departuresLoading by mutableStateOf(false)
        private set
    var departuresError by mutableStateOf<String?>(null)
        private set

    var origin by mutableStateOf<Stop?>(null)
        private set
    var destination by mutableStateOf<Stop?>(null)
        private set
    var originQuery by mutableStateOf("")
        private set
    var destinationQuery by mutableStateOf("")
        private set
    var originMatches by mutableStateOf(emptyList<Stop>())
        private set
    var destinationMatches by mutableStateOf(emptyList<Stop>())
        private set
    var departureDate by mutableStateOf<String?>(null)
        private set
    var departureTime by mutableStateOf<String?>(null)
        private set
    var arriveBy by mutableStateOf(false)
        private set
    var journeyResults by mutableStateOf(emptyList<Journey>())
        private set
    var journeyLoading by mutableStateOf(false)
        private set
    var journeyError by mutableStateOf<String?>(null)
        private set
    private var autoTrack = false

    var service by mutableStateOf<Journey?>(null)
        private set
    var serviceLastRefreshedAt by mutableStateOf<Long?>(null)
        private set
    var serviceRefreshError by mutableStateOf<String?>(null)
        private set
    var trackedJourney by mutableStateOf<Journey?>(null)
        private set
    var enrichmentError by mutableStateOf<String?>(null)
        private set
    var vehicleFilter by mutableStateOf<VehicleMode?>(null)
        private set
    var vehicleSnapshot by mutableStateOf(VehicleSnapshot(emptyList()))
        private set
    var unavailableFeeds by mutableStateOf<List<String>>(emptyList())
        private set
    var lastVehiclesFetchedAt by mutableStateOf<Long?>(null)
        private set
    var selectedVehicleId by mutableStateOf<String?>(null)
        private set
    var focusedVehicle by mutableStateOf<Vehicle?>(null)
        private set
    var vehicleError by mutableStateOf<String?>(null)
        private set
    var mapViewport by mutableStateOf<MapViewport?>(null)
        private set

    var timetable by mutableStateOf(Timetable(station, sydneyDate(), emptyList(), requestedStationId = station.id))
        private set
    var timetableLoading by mutableStateOf(false)
        private set
    var timetableLoadingMore by mutableStateOf(false)
        private set
    var timetableError by mutableStateOf<String?>(null)
        private set
    var timetableOffline by mutableStateOf(false)
        private set
    var favorites by mutableStateOf(repository.favorites())
        private set
    var savedCommutes by mutableStateOf(repository.savedCommutes())
        private set
    var workStation by mutableStateOf(repository.workStation())
        private set
    var savedTimetables by mutableStateOf(repository.savedTimetables())
        private set
    var preferences by mutableStateOf(repository.preferences())
        private set
    var message by mutableStateOf<String?>(null)
        private set

    init {
        origin = station.takeIf { it.id.isNotEmpty() }
        originQuery = station.name
        onboardingHome = homeStation ?: station.takeIf { it.id.isNotEmpty() }
        seedDeparturesFromCache(station.id)
    }

    private fun seedDeparturesFromCache(stationId: String) {
        if (stationId.isEmpty()) {
            departures = emptyList()
            departuresFromCache = false
            lastDeparturesFetchedAt = null
            return
        }
        val cached = repository.cachedDeparturesWithMeta(stationId)
        if (cached != null) {
            departures = if (isDemo) cached.journeys else upcomingDepartures(cached.journeys)
            departuresFromCache = !isDemo
            lastDeparturesFetchedAt = cached.fetchedAt
        } else {
            departures = emptyList()
            departuresFromCache = false
            lastDeparturesFetchedAt = null
        }
    }

    val selectedVehicle: Vehicle?
        get() = resolveSelectedVehicle(
            trackedJourney = trackedJourney,
            focusedVehicle = focusedVehicle,
            selectedVehicleId = selectedVehicleId,
            vehicles = vehicleSnapshot.vehicles,
            filter = vehicleFilter,
        )

    internal fun activeTransitLeg(journey: Journey, nowMs: Long = System.currentTimeMillis()): JourneyLeg? =
        com.nextsignal.transit.activeTransitLeg(journey, nowMs)

    internal fun matchingVehicle(
        journey: Journey,
        vehicles: List<Vehicle>,
        nowMs: Long = System.currentTimeMillis(),
    ): Vehicle? = com.nextsignal.transit.matchingVehicle(journey, vehicles, nowMs)

    fun updateOnboardingStep(step: Int) {
        onboardingStep = step.coerceIn(0, 2)
    }

    fun updateOnboardingHome(stop: Stop?) {
        onboardingHome = stop
    }

    fun updateOnboardingWork(stop: Stop?) {
        onboardingWork = stop
    }

    fun completeOnboarding() {
        onboarded = true
        repository.setOnboarded(true)
        onboardingStep = 0
    }

    fun reopenOnboarding() {
        onboardingStep = 0
        onboardingHome = homeStation ?: station.takeIf { it.id.isNotEmpty() }
        onboardingWork = null
        onboarded = false
        repository.setOnboarded(false)
    }

    fun setForeground(active: Boolean) {
        foreground = active
        if (active) {
            loadAlerts(force = false)
            prefetchTrains()
        }
        applyPolling()
    }

    private fun prefetchTrains() {
        if (isDemo || page == NextScreen.LIVE || trackedJourney != null || !overviewEnabled) return
        val now = System.currentTimeMillis()
        if (vehicleSnapshot.vehicles.isNotEmpty() && (now - lastVehiclesFetchedAtMs) in 0 until 30_000L) {
            return
        }
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            request {
                repository.vehicles(
                    tripId = null,
                    mode = VehicleMode.TRAIN,
                    minLat = DEFAULT_SYDNEY_MIN_LAT,
                    maxLat = DEFAULT_SYDNEY_MAX_LAT,
                    minLon = DEFAULT_SYDNEY_MIN_LON,
                    maxLon = DEFAULT_SYDNEY_MAX_LON,
                    limit = 160,
                )
            }.onSuccess { loaded ->
                if (page != NextScreen.LIVE && trackedJourney == null && overviewEnabled && !loaded.isStaleCache) {
                    val fetchTime = loaded.fetchedAt ?: System.currentTimeMillis()
                    vehicleSnapshot = loaded.copy(
                        vehicles = filterFreshVehicles(loaded.vehicles),
                        fetchedAt = fetchTime,
                    )
                    unavailableFeeds = loaded.unavailableFeeds
                    lastVehiclesFetchedAtMs = fetchTime
                    lastVehiclesFetchedAt = fetchTime
                    lastVehiclesMode = VehicleMode.TRAIN
                    lastVehiclesTripId = null
                    lastVehiclesFocusedKey = null
                    lastVehiclesDiagramMode = false
                    lastVisibleViewport = null
                    lastFetchedPaddedViewport = null
                }
            }
        }
    }

    fun open(page: NextScreen) {
        if (page == this.page) return
        if (page == NextScreen.PLAN && isSchedulePastForToday(departureDate, departureTime)) {
            schedule(null, null, false)
        }
        backStack.addLast(this.page to selectedTab)
        this.page = page
        if (page in primaryScreens) selectedTab = page
        canGoBack = true
        if (page == NextScreen.ALERTS) loadAlerts(force = false)
        applyPolling()
    }

    fun tab(screen: NextScreen) {
        backStack.clear()
        if (screen == NextScreen.LIVE) {
            clearExpiredTrackedJourneyIfNeeded()
        }
        if (screen == NextScreen.PLAN && isSchedulePastForToday(departureDate, departureTime)) {
            schedule(null, null, false)
        }
        page = screen
        selectedTab = screen
        canGoBack = false
        if (screen == NextScreen.ALERTS) loadAlerts(force = false)
        applyPolling()
    }

    private fun clearExpiredTrackedJourneyIfNeeded(nowMs: Long = System.currentTimeMillis()) {
        val current = trackedJourney ?: return
        if (isTrackedJourneyExpired(current, nowMs, TRACKED_EXPIRY_MS)) {
            trackedJourney = null
            selectedVehicleId = null
            focusedVehicle = null
            enrichmentError = null
            enrichJob?.cancel()
            forceNextVehicles = true
            resetPositionPoll(clearSnapshot = true)
        }
    }

    fun back() {
        if (page == NextScreen.RESULTS) {
            autoTrack = false
            journeyJob?.cancel()
            journeyLoading = false
        }
        val (previousPage, previousTab) = backStack.removeLastOrNull() ?: (NextScreen.DEPARTURES to NextScreen.DEPARTURES)
        page = previousPage
        selectedTab = previousTab
        canGoBack = backStack.isNotEmpty()
        applyPolling()
    }

    fun query(kind: Lookup, value: String) {
        when (kind) {
            Lookup.STATION -> stationQuery = value
            Lookup.ORIGIN -> {
                originQuery = value
                origin = null
                journeyError = null
            }
            Lookup.DESTINATION -> {
                destinationQuery = value
                destination = null
                journeyError = null
            }
        }
        lookupJobs.remove(kind)?.cancel()
        setMatches(kind, emptyList())
        if (value.trim().length < 2) return
        lookupJobs[kind] = viewModelScope.launch {
            delay(260)
            val matches = request { repository.stops(value.trim()) }
            val filtered = matches.getOrDefault(emptyList()).filterNot { isNonStopId(it.id) }.take(6)
            setMatches(kind, filtered)
            if (matches.isFailure) {
                message = matches.exceptionOrNull().readable("Stop search is unavailable.")
            }
        }
    }

    fun clearQuery(kind: Lookup) {
        lookupJobs.remove(kind)?.cancel()
        setMatches(kind, emptyList())
        when (kind) {
            Lookup.STATION -> stationQuery = ""
            Lookup.ORIGIN -> {
                originQuery = ""
                origin = null
                journeyError = null
            }
            Lookup.DESTINATION -> {
                destinationQuery = ""
                destination = null
                journeyError = null
            }
        }
    }

    private fun setMatches(kind: Lookup, matches: List<Stop>) {
        when (kind) {
            Lookup.STATION -> stationMatches = matches
            Lookup.ORIGIN -> originMatches = matches
            Lookup.DESTINATION -> destinationMatches = matches
        }
    }

    fun select(kind: Lookup, value: Stop) {
        lookupJobs.remove(kind)?.cancel()
        setMatches(kind, emptyList())
        when (kind) {
            Lookup.STATION -> {
                if (!onboarded) onboardingHome = value
                applyStationSelection(value, clearNearby = true)
            }
            Lookup.ORIGIN -> {
                origin = value
                originQuery = value.name
                journeyError = null
            }
            Lookup.DESTINATION -> {
                destination = value
                destinationQuery = value.name
                if (!onboarded) onboardingWork = value
                journeyError = null
            }
        }
    }

    private fun applyStationSelection(value: Stop, clearNearby: Boolean) {
        val stationChanged = station.id != value.id
        station = value
        repository.rememberStation(value)
        if (clearNearby) nearbyMatches = emptyList()
        if (origin == null || stationChanged) select(Lookup.ORIGIN, value)
        stationQuery = ""
        if (stationChanged) {
            seedDeparturesFromCache(value.id)
            nearbyBusDepartures = emptyList()
            nearbyBusStationId = null
            nearbyBusJob?.cancel()
            departuresError = null
            forceNextDepartures = true
            departurePoll?.cancel()
            departurePoll = null
            mapViewport = ViewportFocusState(mapViewport, preFocusViewport, focusedVehicle)
                .onStationChanged()
                .also { preFocusViewport = it.preFocusViewport }
                .mapViewport
            lastVisibleViewport = null
            lastFetchedPaddedViewport = null
        }
        applyPolling()
    }

    fun returnToHomeStation() {
        val home = homeStation ?: return
        applyStationSelection(home, clearNearby = true)
    }

    fun swap() {
        val from = origin
        val fromText = originQuery
        val fromMatches = originMatches
        origin = destination
        originQuery = destinationQuery
        originMatches = destinationMatches
        destination = from
        destinationQuery = fromText
        destinationMatches = fromMatches
        journeyError = null
        lookupJobs.remove(Lookup.ORIGIN)?.cancel()
        lookupJobs.remove(Lookup.DESTINATION)?.cancel()
    }

    fun schedule(date: String?, time: String?, arrive: Boolean) {
        departureDate = date
        departureTime = time
        arriveBy = arrive
        journeyError = null
    }

    fun trackSeftonShortcut() {
        select(Lookup.ORIGIN, sefton)
        select(Lookup.DESTINATION, central)
        schedule(null, null, false)
        plan(direct = true)
    }

    fun plan(direct: Boolean = false) {
        val validation = validatePlanInputs(
            origin = origin,
            originQuery = originQuery,
            originMatches = originMatches,
            destination = destination,
            destinationQuery = destinationQuery,
            destinationMatches = destinationMatches,
            arriveBy = arriveBy,
            departureTime = departureTime,
        )
        if (validation.error != null) {
            journeyError = validation.error
            if (validation.error == "Choose different departure and arrival stops.") {
                message = validation.error
            }
            return
        }
        val resolvedOrigin = validation.origin!!
        val resolvedDest = validation.destination!!
        if (origin?.id != resolvedOrigin.id) {
            select(Lookup.ORIGIN, resolvedOrigin)
        }
        if (destination?.id != resolvedDest.id) {
            select(Lookup.DESTINATION, resolvedDest)
        }

        journeyJob?.cancel()
        autoTrack = direct
        journeyError = null
        journeyResults = emptyList()
        journeyLoading = true
        open(NextScreen.RESULTS)
        journeyJob = viewModelScope.launch {
            val response = request {
                repository.journeys(resolvedOrigin.id, resolvedDest.id, departureDate, departureTime, arriveBy)
            }
            journeyResults = response.getOrDefault(emptyList())
            journeyError = response.exceptionOrNull()?.readable("Journeys could not be loaded.")
            journeyLoading = false
            val candidate = if (autoTrack && page == NextScreen.RESULTS) {
                journeyResults.firstOrNull { isTrackable(it) && it.legs.count { leg -> leg.mode != "walk" } <= 1 }
            } else null
            autoTrack = false
            if (candidate != null) track(candidate)
        }
    }

    fun details(journey: Journey) {
        favoriteRefreshJob?.cancel()
        service = journey
        serviceLastRefreshedAt = null
        serviceRefreshError = null
        open(NextScreen.SERVICE)
    }

    fun openFavorite(journey: Journey) {
        favoriteRefreshJob?.cancel()
        val initial = normalizeStaleFavorite(journey)
        service = initial
        serviceLastRefreshedAt = null
        serviceRefreshError = null
        open(NextScreen.SERVICE)

        val today = sydneyDate()
        if (!isFavoriteStaleForDate(journey, today)) return

        val fromId = journey.calls.firstOrNull()?.stop?.id?.takeIf { it.isNotBlank() } ?: return
        val toId = journey.calls.lastOrNull()?.stop?.id?.takeIf { it.isNotBlank() && it != fromId }
            ?: journey.destinationStopId?.takeIf { it.isNotBlank() && it != fromId }
        val localHm = riderTime(journey.departure, twelveHour = false, missing = "")
            .takeIf { it.matches(Regex("\\d{2}:\\d{2}")) }

        val targetKey = journeyKey(initial)
        favoriteRefreshJob = viewModelScope.launch {
            val candidatesResult = request {
                if (toId != null) {
                    val primary = repository.journeys(
                        from = fromId,
                        to = toId,
                        date = today,
                        time = localHm,
                        mode = if (journey.legs.count { it.mode != "walk" } <= 1) journey.mode else null,
                    )
                    primary.ifEmpty { repository.departures(fromId) }
                } else {
                    repository.departures(fromId)
                }
            }
            candidatesResult.onSuccess { candidates ->
                val todayMatch = findMatchingTodaysService(journey, candidates)
                if (todayMatch != null && page == NextScreen.SERVICE && service?.let(::journeyKey) == targetKey) {
                    service = todayMatch
                    serviceLastRefreshedAt = System.currentTimeMillis()
                    serviceRefreshError = null
                }
            }.onFailure { err ->
                if (page == NextScreen.SERVICE && service?.let(::journeyKey) == targetKey) {
                    serviceRefreshError = err.readable("Could not check today's live service.")
                }
            }
        }
    }

    fun track(journey: Journey) {
        val previousMode = vehicleFilter
        val cachedEnriched = if (journey.calls.size <= 2 && journey.id.isNotBlank()) {
            enrichedJourneys[journey.id]
        } else null
        val initial = cachedEnriched ?: journey
        val activeLeg = activeTransitLeg(initial)
        val initialMode = activeLeg?.let { parseModeStringOrNull(it.mode) } ?: initial.mode
        trackedJourney = initial
        enrichmentError = null
        serviceLastRefreshedAt = null
        serviceRefreshError = null
        vehicleFilter = initialMode
        selectedVehicleId = null
        focusedVehicle = null
        vehicleError = null
        overviewEnabled = false
        if (previousMode != initialMode && previousMode != null) {
            vehicleSnapshot = VehicleSnapshot(emptyList())
        }
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = false)
        open(NextScreen.LIVE)
        applyPolling()
        if (isTruncatedSummary(initial) && initial.destination.isNotBlank()) {
            enrichTrackedJourney(journey)
        }
    }

    private fun isTruncatedSummary(journey: Journey): Boolean {
        if (journey.calls.size > 2) return false
        if (journey.calls.size < 2) return true
        val hasAllCoords = journey.calls.all { it.stop.lat != null && it.stop.lon != null }
        val hasAllTimes = journey.calls.all { !it.time.isNullOrBlank() }
        // A planned adjacent-stop trip (e.g. Town Hall -> Central, CQ -> Manly) already has
        // arrival time, full stop coords, stop times, and route path — do not falsely warn.
        return journey.arrival == null || !hasAllCoords || !hasAllTimes
    }

    private fun enrichTrackedJourney(base: Journey) {
        enrichJob?.cancel()
        enrichmentError = null
        val fromId = base.calls.firstOrNull()?.stop?.id?.ifBlank { null } ?: station.id
        if (fromId.isBlank()) return
        val destQuery = cleanDestinationQueryForEnrichment(
            destination = base.destination,
            fromId = fromId,
            stationName = station.name,
        )
        val directDestId = base.destinationStopId
            ?.trim()
            ?.takeIf { it.isNotBlank() && !isNonStopId(it) && it != fromId }
        if (directDestId == null && destQuery.isBlank()) return

        val baseDepEpoch = base.departure.asEpoch() ?: base.expected.asEpoch()
        val baseExpEpoch = base.expected.asEpoch() ?: baseDepEpoch
        val queryDateTime = baseDepEpoch?.let {
            Instant.ofEpochMilli((it - 180_000L).coerceAtLeast(0L)).atZone(SYDNEY_ZONE)
        }
        val queryDate = queryDateTime?.format(SYDNEY_DATE_FORMAT)
        val queryTime = queryDateTime?.format(SYDNEY_TIME_FORMAT)

        enrichJob = viewModelScope.launch {
            var lastError: Throwable? = null
            var options: List<Journey> = emptyList()

            if (directDestId != null) {
                val directResult = request {
                    repository.journeys(
                        from = fromId,
                        to = directDestId,
                        date = queryDate,
                        time = queryTime,
                        mode = base.mode,
                    )
                }
                if (directResult.isSuccess) {
                    options = directResult.getOrDefault(emptyList())
                } else {
                    lastError = directResult.exceptionOrNull()
                }
            }

            if (selectEnrichmentCandidate(base, options, baseDepEpoch, baseExpEpoch) == null && destQuery.isNotBlank()) {
                val stopsResult = request { repository.stops(destQuery) }
                if (stopsResult.isFailure && lastError == null) {
                    lastError = stopsResult.exceptionOrNull()
                }
                val destCandidates = stopsResult
                    .getOrDefault(emptyList())
                    .filterNot { isNonStopId(it.id) || it.id == fromId }
                val refLat = base.calls.firstOrNull()?.stop?.lat ?: station.lat
                val refLon = base.calls.firstOrNull()?.stop?.lon ?: station.lon
                val destStop = selectEnrichmentDestStop(base.mode, destCandidates, refLat, refLon)
                if (destStop != null && destStop.id != directDestId) {
                    val fallbackResult = request {
                        repository.journeys(
                            from = fromId,
                            to = destStop.id,
                            date = queryDate,
                            time = queryTime,
                            mode = base.mode,
                        )
                    }
                    if (fallbackResult.isSuccess) {
                        val fallbackOptions = fallbackResult.getOrDefault(emptyList())
                        if (fallbackOptions.isNotEmpty()) {
                            options = fallbackOptions
                            lastError = null
                        }
                    } else if (lastError == null) {
                        lastError = fallbackResult.exceptionOrNull()
                    }
                }
            }

            val enriched = selectEnrichmentCandidate(base, options, baseDepEpoch, baseExpEpoch)
            if (enriched == null) {
                // If a matching 2-stop journey IS returned, the service is genuinely adjacent (1 stop apart) — not unavailable.
                val confirmedTwoStop = selectEnrichmentCandidate(
                    base = base,
                    options = options,
                    baseDepEpoch = baseDepEpoch,
                    baseExpEpoch = baseExpEpoch,
                    allowEqualSize = true,
                )
                if (confirmedTwoStop != null) {
                    val mergedComplete = mergeEnrichedSingleLegJourney(base, confirmedTwoStop)
                    enrichmentError = null
                    if (base.id.isNotBlank()) {
                        enrichedJourneys[base.id] = mergedComplete
                        if (mergedComplete.id.isNotBlank() && mergedComplete.id != base.id) {
                            enrichedJourneys[mergedComplete.id] = mergedComplete
                        }
                    }
                    if (trackedJourney?.id == base.id) trackedJourney = mergedComplete
                    if (service?.id == base.id) service = service?.let { current -> mergeUpdatedJourney(current, mergedComplete) }
                    return@launch
                }
                if (trackedJourney?.id == base.id) {
                    enrichmentError = lastError?.readable("Full stop list is unavailable for this service.")
                        ?: "Full stop list is unavailable for this service."
                }
                return@launch
            }

            val merged = mergeEnrichedSingleLegJourney(base, enriched)
            val idChanged = merged.id != base.id
            enrichmentError = null
            if (base.id.isNotBlank()) {
                enrichedJourneys[base.id] = merged
                if (merged.id.isNotBlank() && merged.id != base.id) {
                    enrichedJourneys[merged.id] = merged
                }
            }
            if (trackedJourney?.id == base.id) {
                trackedJourney = merged
            }
            if (service?.id == base.id) {
                service = service?.let { current -> mergeUpdatedJourney(current, merged) }
            }
            if (idChanged && page == NextScreen.LIVE && trackedJourney?.id == merged.id) {
                forceNextVehicles = true
                resetPositionPoll(clearSnapshot = false)
                applyPolling()
            }
        }
    }

    fun filter(mode: VehicleMode?) {
        if (trackedJourney != null && mode != trackedJourney?.mode) {
            trackedJourney = null
            enrichmentError = null
            overviewEnabled = true
        }
        if (vehicleFilter == mode) return
        vehicleFilter = mode
        selectedVehicleId = null
        focusedVehicle = null
        preFocusViewport = null
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = true)
        applyPolling()
    }

    fun setDiagramMode(enabled: Boolean) {
        if (_diagramMode == enabled) return
        _diagramMode = enabled
        if (page == NextScreen.LIVE && trackedJourney == null && overviewEnabled && focusedVehicle == null) {
            forceNextVehicles = true
            resetPositionPoll(clearSnapshot = false)
            applyPolling()
        }
    }

    fun retryVehicles() {
        vehicleError = null
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = false)
        applyPolling()
    }

    fun enableOverview() {
        trackedJourney = null
        enrichmentError = null
        enrichJob?.cancel()
        selectedVehicleId = null
        focusedVehicle = null
        preFocusViewport = null
        serviceLastRefreshedAt = null
        serviceRefreshError = null
        overviewEnabled = true
        vehicleFilter = VehicleMode.TRAIN
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = true)
        applyPolling()
    }

    fun onMapCameraIdle(minLat: Double, maxLat: Double, minLon: Double, maxLon: Double, zoom: Double) {
        if (!minLat.isFinite() || !maxLat.isFinite() || !minLon.isFinite() || !maxLon.isFinite() || !zoom.isFinite()) return
        if (minLat >= maxLat || minLon >= maxLon) return
        if (minLat < -90.0 || maxLat > 90.0 || minLon < -180.0 || maxLon > 180.0) return
        if (focusedVehicle != null) return

        val nextViewport = MapViewport(minLat = minLat, maxLat = maxLat, minLon = minLon, maxLon = maxLon, zoom = zoom)
        val nextFocus = ViewportFocusState(mapViewport, preFocusViewport, focusedVehicle).onCameraIdle(nextViewport)
        mapViewport = nextFocus.mapViewport
        preFocusViewport = nextFocus.preFocusViewport

        if (page != NextScreen.LIVE || !overviewEnabled || trackedJourney != null || diagramMode) return
        if (vehicleFilter in setOf(VehicleMode.METRO, VehicleMode.FERRY, VehicleMode.LIGHT_RAIL)) return

        cameraIdleJob?.cancel()
        cameraIdleJob = viewModelScope.launch {
            delay(CAMERA_IDLE_DEBOUNCE_MS)
            val now = System.currentTimeMillis()
            val shouldFetch = shouldFetchViewportVehicles(
                visible = nextViewport,
                lastVisible = lastVisibleViewport,
                lastFetchedPadded = lastFetchedPaddedViewport,
                lastFetchedAt = lastVehiclesFetchedAtMs,
                lastMode = lastVehiclesMode,
                currentMode = vehicleFilter,
                nowMs = now,
            )
            if (shouldFetch) {
                forceNextVehicles = true
                resetPositionPoll(clearSnapshot = false)
                applyPolling()
            }
        }
    }

    private fun resetPositionPoll(clearSnapshot: Boolean = true) {
        positionPoll?.cancel()
        positionPoll = null
        if (clearSnapshot) {
            vehicleSnapshot = VehicleSnapshot(emptyList())
            unavailableFeeds = emptyList()
        }
    }

    fun findNearby() {
        if (nearbyLoading) return
        nearbyLoading = true
        viewModelScope.launch {
            request {
                val location = nearbyLocationResult(getApplication<Application>())
                val stops = repository.nearbyStops(location.lat, location.lon)
                location to stops
            }.onSuccess { (location, raw) ->
                nearbyLocationInfo = location
                val ranked = rankNearbyStops(raw, location.lat, location.lon)
                nearbyMatches = ranked
                val closest = ranked.firstOrNull()
                if (closest == null) {
                    message = "No nearby stops found. Search by name to continue."
                } else if (shouldAutoSelectNearby(location)) {
                    applyStationSelection(closest, clearNearby = false)
                } else {
                    message = if (location.isApproximate) {
                        "Approximate location — tap a nearby stop below to switch."
                    } else {
                        "Location fix is over a minute old — tap a nearby stop below to confirm."
                    }
                }
            }.onFailure { message = it.readable("Location is unavailable. Search for a station instead.") }
            nearbyLoading = false
        }
    }

    fun locationDenied() { message = "Location is off. You can search for a station by name." }

    fun choose(vehicle: Vehicle) {
        val journey = trackedJourney
        if (journey != null && matchingVehicle(journey, listOf(vehicle)) == null) {
            trackedJourney = null
            enrichmentError = null
        }
        selectedVehicleId = vehicleKey(vehicle)
        if (trackedJourney == null) {
            val nextFocus = ViewportFocusState(mapViewport, preFocusViewport, focusedVehicle).onFocusVehicle(vehicle)
            mapViewport = nextFocus.mapViewport
            preFocusViewport = nextFocus.preFocusViewport
            focusedVehicle = nextFocus.focusedVehicle
            forceNextVehicles = true
            resetPositionPoll(clearSnapshot = false)
            applyPolling()
        }
    }

    fun clearVehicleFocus() {
        val nextFocus = ViewportFocusState(mapViewport, preFocusViewport, focusedVehicle).onClearFocus()
        mapViewport = nextFocus.mapViewport
        preFocusViewport = nextFocus.preFocusViewport
        focusedVehicle = nextFocus.focusedVehicle
        selectedVehicleId = null
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = false)
        applyPolling()
    }

    fun setHomeAndWork(home: Stop, work: Stop?) {
        repository.rememberHomeStation(home)
        homeStation = home
        onboardingHome = home
        select(Lookup.STATION, home)
        if (work != null) {
            repository.rememberWorkStation(work)
            workStation = work
            onboardingWork = work
            if (work.id != home.id) {
                val forward = SavedCommute(
                    id = "home-to-work",
                    label = "Home to Work",
                    origin = home,
                    destination = work,
                )
                repository.saveCommute(forward)
                val afterForward = repository.savedCommutes()
                if (afterForward.size < 8 || afterForward.any { it.origin.id == work.id && it.destination.id == home.id }) {
                    val reverse = SavedCommute(
                        id = "work-to-home",
                        label = "Work to Home",
                        origin = work,
                        destination = home,
                    )
                    repository.saveCommute(reverse)
                }
                savedCommutes = repository.savedCommutes()
            }
        }
    }

    fun isCommuteSaved(from: Stop?, to: Stop?): Boolean =
        com.nextsignal.transit.isCommuteSaved(savedCommutes, from, to)

    fun addCommute(label: String = "", from: Stop, to: Stop) {
        if (from.id.isBlank() || to.id.isBlank() || from.id == to.id) return
        val cleanLabel = label.trim().ifBlank { "${from.name} to ${to.name}" }
        val commute = SavedCommute(
            id = "${from.id}|${to.id}",
            label = cleanLabel,
            origin = from,
            destination = to,
        )
        repository.saveCommute(commute)
        savedCommutes = repository.savedCommutes()
    }

    fun removeCommute(id: String) {
        repository.removeCommute(id)
        savedCommutes = repository.savedCommutes()
    }

    fun openCommute(commute: SavedCommute) {
        select(Lookup.ORIGIN, commute.origin)
        select(Lookup.DESTINATION, commute.destination)
        schedule(null, null, false)
        plan()
    }

    fun showTimetable(stop: Stop = station) {
        if (stop.id.isEmpty()) return
        timetableOffline = false
        timetableLoadingMore = false
        timetable = Timetable(stop, sydneyDate(), emptyList(), requestedStationId = stop.id)
        open(NextScreen.TIMETABLE)
        loadTimetable(timetable.date)
    }

    fun loadTimetable(date: String) {
        loadTimetableAt(date, explicitTime = null)
    }

    fun loadEarlierTimetable() {
        loadTimetableAt(timetable.date, explicitTime = "00:00")
    }

    private fun loadTimetableAt(date: String, explicitTime: String?) {
        timetableJob?.cancel()
        val stop = timetable.station
        val stationId = timetable.requestedStationId?.takeIf { it.isNotBlank() } ?: stop.id
        val effectiveTime = explicitTime ?: if (date == sydneyDate()) sydneyNowHm() else "00:00"
        val saved = savedTimetables.firstOrNull {
            (it.requestedStationId?.takeIf(String::isNotBlank) ?: it.station.id) == stationId &&
                it.date == date
        }
        timetable = saved ?: Timetable(
            station = stop,
            date = date,
            journeys = emptyList(),
            requestedStationId = stationId,
            requestedTime = effectiveTime,
        )
        timetableOffline = saved != null
        timetableError = null
        timetableLoading = true
        timetableLoadingMore = false
        timetableJob = viewModelScope.launch {
            val response = request { repository.timetable(stationId, date, effectiveTime) }
            response.onSuccess { loaded ->
                timetable = loaded.copy(
                    requestedStationId = loaded.requestedStationId ?: stationId,
                    requestedTime = loaded.requestedTime ?: effectiveTime,
                )
                timetableOffline = false
            }.onFailure {
                timetableError = it.readable("The timetable could not be loaded.")
            }
            timetableLoading = false
        }
    }

    fun loadMoreTimetable() {
        if (timetableLoading || timetableLoadingMore) return
        val current = timetable
        val rawNextTime = current.nextTime?.takeIf { it.isNotBlank() } ?: return
        val nextQueryTime = resolveNextTimetableTime(rawNextTime, current.requestedTime)
        if (nextQueryTime == null) {
            timetable = current.copy(completeness = "complete", nextTime = null)
            return
        }
        val stationId = current.requestedStationId?.takeIf { it.isNotBlank() } ?: current.station.id
        timetableJob?.cancel()
        timetableLoadingMore = true
        timetableError = null
        timetableJob = viewModelScope.launch {
            val response = request { repository.timetable(stationId, current.date, nextQueryTime) }
            response.onSuccess { pageResult ->
                val merged = mergeTimetableJourneys(current.journeys, pageResult.journeys)
                timetable = pageResult.copy(
                    station = current.station,
                    date = current.date,
                    journeys = merged,
                    requestedStationId = pageResult.requestedStationId ?: stationId,
                    requestedTime = nextQueryTime,
                    nextTime = pageResult.nextTime,
                    completeness = pageResult.completeness,
                )
                timetableOffline = false
            }.onFailure {
                timetableError = it.readable("Later departures could not be loaded.")
            }
            timetableLoadingMore = false
        }
    }

    fun reopenTimetable(saved: Timetable) {
        timetableJob?.cancel()
        timetable = saved
        timetableLoading = false
        timetableLoadingMore = false
        timetableError = null
        timetableOffline = true
        open(NextScreen.TIMETABLE)
    }

    fun saveTimetable(value: Timetable) {
        if (timetableLoading || value.journeys.isEmpty()) return
        repository.saveTimetable(value)
        savedTimetables = repository.savedTimetables()
        message = "Timetable saved to this device."
    }

    fun removeTimetable(value: Timetable) {
        val stationId = value.requestedStationId?.takeIf { it.isNotBlank() } ?: value.station.id
        repository.removeTimetable(stationId, value.date)
        savedTimetables = repository.savedTimetables()
    }

    fun isFavorite(journey: Journey): Boolean {
        val key = journeyKey(journey)
        return favorites.any { journeyKey(it) == key }
    }

    fun favorite(journey: Journey) {
        repository.toggleFavorite(journey)
        favorites = repository.favorites()
    }

    fun alertsForSavedTrips(): List<ServiceAlert> =
        alertsForSavedTrips(alerts, favorites, savedCommutes, preferences.notifications)

    fun retryDepartures() {
        departurePoll?.cancel()
        departurePoll = null
        departuresError = null
        forceNextDepartures = true
        departuresLoading = departures.isEmpty()
        applyPolling()
    }

    fun retryJourneys() {
        if (origin == null || destination == null) return
        plan(direct = false)
    }

    fun retryTimetable() {
        loadTimetable(timetable.date)
    }

    fun refreshAlerts() {
        loadAlerts(force = true)
    }

    private fun loadAlerts(force: Boolean = false) {
        if (alertsJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!force && alerts.isNotEmpty() && (now - lastAlertsFetchedAt) in 0 until ALERTS_TTL_MS) {
            return
        }
        alertsJob = viewModelScope.launch {
            alertsLoading = alerts.isEmpty()
            request { repository.alerts() }.onSuccess {
                alerts = it
                alertsError = null
                lastAlertsFetchedAt = System.currentTimeMillis()
            }.onFailure {
                alertsError = it.readable("Service alerts are unavailable right now.")
            }
            alertsLoading = false
        }
    }

    private fun maybeLoadNearbyBusAlternatives(stop: Stop, loadedDepartures: List<Journey>) {
        if (isDemo || stop.id.isBlank()) return
        val now = System.currentTimeMillis()
        val isTrainOrMetroStop = shouldLoadNearbyBusAlternatives(stop, loadedDepartures)

        if (!isTrainOrMetroStop) {
            if (nearbyBusDepartures.isNotEmpty() || nearbyBusStationId != null) {
                nearbyBusDepartures = emptyList()
                nearbyBusStationId = null
            }
            nearbyBusJob?.cancel()
            return
        }

        val nextRailEpoch = loadedDepartures
            .filter { it.mode == VehicleMode.TRAIN || it.mode == VehicleMode.METRO }
            .mapNotNull { departureEpoch(it.expected ?: it.departure) }
            .filter { it >= now - 60_000L }
            .minOrNull()
        val railSoon = nextRailEpoch != null && (nextRailEpoch - now) <= 45 * 60_000L
        if (railSoon) {
            if (nearbyBusStationId == stop.id && nearbyBusDepartures.isNotEmpty()) {
                nearbyBusDepartures = emptyList()
                nearbyBusStationId = null
            }
            return
        }

        val lastAttempt = nearbyBusAttemptedAt[stop.id] ?: 0L
        if ((now - lastAttempt) in 0 until NEARBY_BUS_COOLDOWN_MS) {
            return
        }
        if (nearbyBusStationId == stop.id && nearbyBusJob?.isActive == true) {
            return
        }
        if (nearbyBusAttemptedAt.size >= MAX_TRACKED_CACHE_KEYS) {
            nearbyBusAttemptedAt.clear()
        }
        nearbyBusAttemptedAt[stop.id] = now
        nearbyBusStationId = stop.id
        nearbyBusJob?.cancel()
        nearbyBusJob = viewModelScope.launch {
            var lat = stop.lat
            var lon = stop.lon
            if (lat == null || lon == null) {
                val known = KNOWN_STATION_COORDS[stop.id]
                if (known != null) {
                    lat = known.first
                    lon = known.second
                } else {
                    val found = request { repository.stops(stop.name) }.getOrDefault(emptyList())
                        .firstOrNull { (it.id == stop.id || it.name.contains(stop.name, ignoreCase = true)) && it.lat != null && it.lon != null }
                    lat = found?.lat
                    lon = found?.lon
                }
            }
            if (lat == null || lon == null) return@launch
            val nearby = request { repository.nearbyStops(lat, lon) }.getOrDefault(emptyList())
            val busStops = nearby.filter { candidate ->
                candidate.id != stop.id &&
                    !candidate.name.contains("station, platform", ignoreCase = true) &&
                    !TRAIN_STATION_ID_REGEX.matches(candidate.id.trim())
            }.take(3)
            val collected = mutableListOf<Journey>()
            for (busStop in busStops) {
                val stopDeps = request { repository.departures(busStop.id) }.getOrDefault(emptyList())
                stopDeps.filter { dep ->
                    dep.mode == VehicleMode.BUS &&
                        (departureEpoch(dep.expected ?: dep.departure)?.let { it >= now - 60_000L } ?: true)
                }.take(3).forEach { dep ->
                    collected += dep
                }
            }
            val sorted = collected.sortedBy { departureEpoch(it.expected ?: it.departure) ?: Long.MAX_VALUE }
            if (station.id == stop.id) {
                nearbyBusDepartures = sorted.take(6)
            }
        }
    }

    fun savePreferences(value: SignalPreferences) {
        repository.savePreferences(value)
        preferences = value
    }

    fun dismissMessage() { message = null }

    private fun applyPolling() {
        if (foreground && page == NextScreen.DEPARTURES && station.id.isNotEmpty()) {
            if (departurePoll?.isActive != true) departurePoll = viewModelScope.launch {
                departuresLoading = departures.isEmpty()
                while (isActive) {
                    val stop = station
                    val now = System.currentTimeMillis()
                    val lastAt = lastDeparturesFetchedAt
                    val age = if (lastAt != null) now - lastAt else Long.MAX_VALUE
                    if (!forceNextDepartures &&
                        !departuresFromCache &&
                        lastDeparturesStationId == stop.id &&
                        departures.isNotEmpty() &&
                        age in 0 until DEPARTURES_COOLDOWN_MS
                    ) {
                        departuresLoading = false
                        delay((DEPARTURES_POLL_MS - age).coerceAtLeast(1_000L))
                        continue
                    }
                    forceNextDepartures = false
                    request { repository.departures(stop.id) }.onSuccess { loaded ->
                        departures = if (isDemo) loaded else upcomingDepartures(loaded)
                        departuresFromCache = false
                        departuresError = null
                        lastDeparturesStationId = stop.id
                        lastDeparturesFetchedAt = System.currentTimeMillis()
                        maybeLoadNearbyBusAlternatives(stop, loaded)
                    }.onFailure {
                        departuresError = it.readable("Departures could not be refreshed.")
                    }
                    departuresLoading = false
                    delay(DEPARTURES_POLL_MS)
                }
            }
        } else {
            departurePoll?.cancel()
            departurePoll = null
        }

        if (foreground && page == NextScreen.LIVE && (trackedJourney != null || overviewEnabled)) {
            if (positionPoll?.isActive != true) positionPoll = viewModelScope.launch {
                while (isActive) {
                    val tracked = trackedJourney
                    val activeLeg = tracked?.let { activeTransitLeg(it) }
                    val transitLegs = tracked?.legs?.filter { !it.mode.equals("walk", ignoreCase = true) }.orEmpty()
                    val activeLegIndex = if (activeLeg != null) transitLegs.indexOf(activeLeg) else 0
                    val activeTripId = when {
                        tracked == null -> null
                        activeLegIndex > 0 -> activeLeg?.tripId?.takeIf { it.isNotBlank() }
                        else -> activeLeg?.tripId?.takeIf { it.isNotBlank() } ?: tracked.id.takeIf { it.isNotBlank() }
                    }
                    val targetTrackedMode = activeLeg?.let { parseModeStringOrNull(it.mode) } ?: tracked?.mode
                    if (tracked != null && targetTrackedMode != null && vehicleFilter != targetTrackedMode) {
                        vehicleFilter = targetTrackedMode
                    }

                    val activeFocus = if (tracked == null) focusedVehicle else null
                    val activeFocusKey = activeFocus?.let(::vehicleKey)
                    val activeMode = if (tracked != null) targetTrackedMode else vehicleFilter
                    val inDiagramOverview = tracked == null && activeFocus == null && diagramMode

                    if (tracked != null && activeTripId == null) {
                        vehicleSnapshot = VehicleSnapshot(emptyList(), fetchedAt = System.currentTimeMillis())
                        unavailableFeeds = emptyList()
                        vehicleError = null
                        delay(VEHICLES_POLL_MS)
                        continue
                    }

                    val now = System.currentTimeMillis()
                    val age = now - lastVehiclesFetchedAtMs
                    if (!forceNextVehicles &&
                        lastVehiclesMode == activeMode &&
                        lastVehiclesTripId == activeTripId &&
                        lastVehiclesFocusedKey == activeFocusKey &&
                        lastVehiclesDiagramMode == inDiagramOverview &&
                        vehicleSnapshot.vehicles.isNotEmpty() &&
                        age in 0 until VEHICLES_COOLDOWN_MS
                    ) {
                        delay((VEHICLES_POLL_MS - age).coerceAtLeast(1_000L))
                        continue
                    }
                    forceNextVehicles = false

                    val isSmallSydneyWideMode = activeMode in setOf(
                        VehicleMode.METRO,
                        VehicleMode.FERRY,
                        VehicleMode.LIGHT_RAIL,
                    )
                    val visible = if (activeTripId == null && activeFocus == null && !inDiagramOverview && !isSmallSydneyWideMode) {
                        mapViewport
                    } else null
                    val padded = visible?.let { padViewport(it, VIEWPORT_PAD_FACTOR) }

                    val snapshotResult: Result<VehicleSnapshot> = when {
                        activeTripId != null -> request {
                            repository.vehicles(tripId = activeTripId, mode = activeMode)
                        }
                        activeFocus != null -> request {
                            if (activeFocus.tripId.isNotBlank()) {
                                repository.vehicles(tripId = activeFocus.tripId, mode = activeFocus.mode)
                            } else {
                                repository.vehicles(
                                    tripId = null,
                                    mode = activeFocus.mode,
                                    minLat = (activeFocus.lat - 0.025).coerceIn(-90.0, 90.0),
                                    maxLat = (activeFocus.lat + 0.025).coerceIn(-90.0, 90.0),
                                    minLon = (activeFocus.lon - 0.025).coerceIn(-180.0, 180.0),
                                    maxLon = (activeFocus.lon + 0.025).coerceIn(-180.0, 180.0),
                                    limit = 50,
                                )
                            }
                        }
                        inDiagramOverview -> fetchDiagramVehicles { mode, lim ->
                            repository.vehicles(
                                tripId = null,
                                mode = mode,
                                minLat = DEFAULT_SYDNEY_MIN_LAT,
                                maxLat = DEFAULT_SYDNEY_MAX_LAT,
                                minLon = DEFAULT_SYDNEY_MIN_LON,
                                maxLon = DEFAULT_SYDNEY_MAX_LON,
                                limit = lim,
                            )
                        }
                        else -> request {
                            repository.vehicles(
                                tripId = null,
                                mode = activeMode,
                                minLat = padded?.minLat ?: DEFAULT_SYDNEY_MIN_LAT,
                                maxLat = padded?.maxLat ?: DEFAULT_SYDNEY_MAX_LAT,
                                minLon = padded?.minLon ?: DEFAULT_SYDNEY_MIN_LON,
                                maxLon = padded?.maxLon ?: DEFAULT_SYDNEY_MAX_LON,
                                limit = DEFAULT_VEHICLE_LIMIT,
                            )
                        }
                    }

                    snapshotResult.onSuccess { loaded ->
                        val isOverviewFilter = activeTripId == null && activeFocus == null
                        val outcome = resolveVehicleSnapshotOutcome(
                            loaded = loaded,
                            previousFetchedAt = lastVehiclesFetchedAt,
                            filterFresh = isOverviewFilter,
                        )
                        vehicleSnapshot = outcome.snapshot
                        unavailableFeeds = outcome.unavailableFeeds
                        outcome.fetchedAt?.let {
                            lastVehiclesFetchedAtMs = it
                            lastVehiclesFetchedAt = it
                        }
                        vehicleError = outcome.vehicleError
                        lastVehiclesMode = activeMode
                        lastVehiclesTripId = activeTripId
                        lastVehiclesFocusedKey = activeFocusKey
                        lastVehiclesDiagramMode = inDiagramOverview
                        if (isOverviewFilter && !inDiagramOverview) {
                            lastVisibleViewport = visible
                            lastFetchedPaddedViewport = padded
                        }
                        val vehicles = outcome.snapshot.vehicles
                        focusedVehicle?.let { current ->
                            val key = vehicleKey(current)
                            val updated = vehicles.firstOrNull { vehicleKey(it) == key }
                                ?: vehicles.firstOrNull {
                                    current.tripId.isNotBlank() && it.tripId == current.tripId && it.mode == current.mode
                                }
                            focusedVehicle = updated ?: current
                        }
                    }.onFailure {
                        vehicleError = it.readable("Vehicle positions could not be refreshed.")
                    }
                    delay(VEHICLES_POLL_MS)
                }
            }
        } else {
            positionPoll?.cancel()
            positionPoll = null
        }

        val activeServiceTarget = when {
            foreground && page == NextScreen.LIVE && trackedJourney != null -> trackedJourney
            foreground && page == NextScreen.SERVICE && service != null -> service
            else -> null
        }
        if (activeServiceTarget != null && !isDemo) {
            if (serviceRefreshJob?.isActive != true) {
                serviceRefreshJob = viewModelScope.launch {
                    while (isActive) {
                        delay(SERVICE_REFRESH_MS)
                        val target = when {
                            page == NextScreen.LIVE -> trackedJourney
                            page == NextScreen.SERVICE -> service
                            else -> null
                        } ?: break
                        refreshActiveService(target)
                    }
                }
            }
        } else {
            serviceRefreshJob?.cancel()
            serviceRefreshJob = null
        }
    }

    private suspend fun refreshActiveService(target: Journey) {
        val fromId = target.calls.firstOrNull()?.stop?.id?.takeIf { it.isNotBlank() }
            ?: station.id.takeIf { it.isNotBlank() }
            ?: return
        val toId = target.calls.lastOrNull()?.stop?.id?.takeIf { it.isNotBlank() && it != fromId }
            ?: target.destinationStopId?.takeIf { it.isNotBlank() && it != fromId }
        val depEpoch = target.departure.asEpoch() ?: target.expected.asEpoch()
        val queryDateTime = depEpoch?.let {
            Instant.ofEpochMilli((it - 180_000L).coerceAtLeast(0L)).atZone(SYDNEY_ZONE)
        }
        val queryDate = queryDateTime?.format(SYDNEY_DATE_FORMAT) ?: target.serviceDate ?: sydneyDate()
        val queryTime = queryDateTime?.format(SYDNEY_TIME_FORMAT)
        val isSingleLeg = target.legs.count { !it.mode.equals("walk", ignoreCase = true) } <= 1

        var lastError: Throwable? = null
        var updatedCandidate: Journey? = null

        if (toId != null) {
            val journeysRes = request {
                repository.journeys(
                    from = fromId,
                    to = toId,
                    date = queryDate,
                    time = queryTime,
                    mode = if (isSingleLeg) target.mode else null,
                )
            }
            if (journeysRes.isSuccess) {
                updatedCandidate = findMatchingJourneyForRefresh(target, journeysRes.getOrDefault(emptyList()))
            } else {
                lastError = journeysRes.exceptionOrNull()
            }
        }

        if (updatedCandidate == null) {
            val depsRes = request { repository.departures(fromId) }
            if (depsRes.isSuccess) {
                updatedCandidate = findMatchingJourneyForRefresh(target, depsRes.getOrDefault(emptyList()))
                lastError = null
            } else if (lastError == null) {
                lastError = depsRes.exceptionOrNull()
            }
        }

        val matched = updatedCandidate
        if (matched != null) {
            val merged = mergeUpdatedJourney(target, matched)
            if (trackedJourney?.id == target.id) {
                trackedJourney = merged
                if (target.id.isNotBlank()) enrichedJourneys[target.id] = merged
                if (merged.id.isNotBlank() && merged.id != target.id) enrichedJourneys[merged.id] = merged
            }
            if (service?.id == target.id) {
                service = merged
            }
            serviceLastRefreshedAt = System.currentTimeMillis()
            serviceRefreshError = null
        } else if (lastError != null) {
            serviceRefreshError = lastError.readable("Service details could not be refreshed.")
        }
    }
}

private val NEARBY_STREET_STOP_REGEX = Regex("\\b(?:opp|near|at|before|after)\\b", RegexOption.IGNORE_CASE)

internal fun shouldLoadNearbyBusAlternatives(
    stop: Stop,
    loadedDepartures: List<Journey> = emptyList(),
): Boolean {
    if (stop.id.isBlank()) return false
    if (stop.mode == VehicleMode.TRAIN || stop.mode == VehicleMode.METRO) return true
    if (stop.modes.any { it == VehicleMode.TRAIN || it == VehicleMode.METRO }) return true
    if (loadedDepartures.any { it.mode == VehicleMode.TRAIN || it.mode == VehicleMode.METRO }) return true
    val isStreetBus = NEARBY_STREET_STOP_REGEX.containsMatchIn(stop.name) || stop.id.startsWith("G", ignoreCase = true)
    return !isStreetBus &&
        stop.mode != VehicleMode.FERRY &&
        stop.mode != VehicleMode.BUS &&
        stop.mode != VehicleMode.LIGHT_RAIL &&
        stop.name.contains("Station", ignoreCase = true)
}

internal fun resolveInitialStation(home: Stop?, last: Stop?, fallback: Stop): Stop =
    home ?: last ?: fallback

internal fun isCommuteSaved(commutes: List<SavedCommute>, from: Stop?, to: Stop?): Boolean {
    if (from == null || to == null) return false
    if (from.id.isBlank() || to.id.isBlank() || from.id == to.id) return false
    return commutes.any { it.origin.id == from.id && it.destination.id == to.id }
}

internal data class ViewportFocusState(
    val mapViewport: MapViewport? = null,
    val preFocusViewport: MapViewport? = null,
    val focusedVehicle: Vehicle? = null,
) {
    fun onCameraIdle(nextViewport: MapViewport): ViewportFocusState =
        if (focusedVehicle != null) this else copy(mapViewport = nextViewport)

    fun onFocusVehicle(vehicle: Vehicle): ViewportFocusState =
        copy(
            preFocusViewport = if (focusedVehicle == null) mapViewport else preFocusViewport,
            focusedVehicle = vehicle,
        )

    fun onClearFocus(): ViewportFocusState =
        copy(
            mapViewport = preFocusViewport ?: mapViewport,
            preFocusViewport = null,
            focusedVehicle = null,
        )

    fun onStationChanged(): ViewportFocusState =
        copy(mapViewport = null, preFocusViewport = null)
}

internal fun resolveSelectedVehicle(
    trackedJourney: Journey?,
    focusedVehicle: Vehicle?,
    selectedVehicleId: String?,
    vehicles: List<Vehicle>,
    filter: VehicleMode?,
    nowMs: Long = System.currentTimeMillis(),
): Vehicle? {
    if (trackedJourney != null) return matchingVehicle(trackedJourney, vehicles, nowMs)
    focusedVehicle?.let { return it }
    val requested = selectedVehicleId ?: return null
    val byMode = vehicles.filter { filter == null || it.mode == filter }
    val fresh = filterFreshVehicles(byMode, nowMs)
    return fresh.firstOrNull { vehicleKey(it) == requested }
        ?: byMode.firstOrNull { vehicleKey(it) == requested }
}

internal data class PlanValidationResult(
    val origin: Stop? = null,
    val destination: Stop? = null,
    val error: String? = null,
)

internal fun validatePlanInputs(
    origin: Stop?,
    originQuery: String,
    originMatches: List<Stop>,
    destination: Stop?,
    destinationQuery: String,
    destinationMatches: List<Stop>,
    arriveBy: Boolean,
    departureTime: String?,
): PlanValidationResult {
    val resolvedOrigin = resolvePlannerStop(origin, originQuery, originMatches)
        ?: return PlanValidationResult(error = "Choose a departure stop from the list.")
    val resolvedDest = resolvePlannerStop(destination, destinationQuery, destinationMatches)
        ?: return PlanValidationResult(error = "Choose a destination stop from the list.")
    if (resolvedOrigin.id == resolvedDest.id) {
        return PlanValidationResult(error = "Choose different departure and arrival stops.")
    }
    if (arriveBy && departureTime == null) {
        return PlanValidationResult(error = "Choose an arrival time before searching.")
    }
    return PlanValidationResult(origin = resolvedOrigin, destination = resolvedDest)
}

internal data class VehicleSnapshotOutcome(
    val snapshot: VehicleSnapshot,
    val fetchedAt: Long?,
    val vehicleError: String?,
    val unavailableFeeds: List<String>,
)

internal fun resolveVehicleSnapshotOutcome(
    loaded: VehicleSnapshot,
    previousFetchedAt: Long?,
    filterFresh: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): VehicleSnapshotOutcome {
    val vehicles = if (filterFresh) filterFreshVehicles(loaded.vehicles, nowMs) else loaded.vehicles
    return if (loaded.isStaleCache) {
        VehicleSnapshotOutcome(
            snapshot = loaded.copy(vehicles = vehicles),
            fetchedAt = loaded.fetchedAt ?: previousFetchedAt,
            vehicleError = resolveStaleVehicleError(loaded),
            unavailableFeeds = loaded.unavailableFeeds,
        )
    } else {
        val effectiveFetchedAt = loaded.fetchedAt ?: nowMs
        VehicleSnapshotOutcome(
            snapshot = loaded.copy(vehicles = vehicles, fetchedAt = effectiveFetchedAt),
            fetchedAt = effectiveFetchedAt,
            vehicleError = null,
            unavailableFeeds = loaded.unavailableFeeds,
        )
    }
}

internal fun cleanDestinationQueryForEnrichment(
    destination: String,
    fromId: String,
    stationName: String,
): String {
    val isCityCircle = destination.contains("city circle", ignoreCase = true)
    val rawDest = destination
        .substringBefore(',')
        .replace(Regex("\\s+-\\s+to\\s+.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s+via\\s+.*$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\s*\\([^)]*\\)\\s*"), " ")
        .replace(Regex("\\b(?:all stops|limited stops|city circle|SC)\\b", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\s+(?:Station|Stn)$", RegexOption.IGNORE_CASE), "")
        .replace(Regex("^City\\s+(?=[A-Z])", RegexOption.IGNORE_CASE), "")
        .trim()
    return when {
        rawDest.isNotBlank() -> rawDest
        isCityCircle -> if (fromId == "200020" || stationName.contains("circular quay", ignoreCase = true)) "Museum" else "Circular Quay"
        else -> ""
    }
}

internal fun shouldAutoSelectNearby(result: NearbyLocationResult): Boolean =
    !result.isApproximate && result.ageMs <= NEARBY_AUTO_SELECT_MAX_AGE_MS

internal fun resolveStaleVehicleError(snapshot: VehicleSnapshot): String {
    snapshot.cacheError?.takeIf { it.isNotBlank() }?.let { return it }
    val timeLabel = snapshot.fetchedAt?.let {
        riderTime(Instant.ofEpochMilli(it).toString(), twelveHour = false, missing = "")
    }?.takeIf { it.isNotBlank() }
    return if (timeLabel != null) "Showing cached positions from $timeLabel" else "Showing cached vehicle positions"
}

internal fun upcomingDepartures(
    departures: List<Journey>,
    nowMs: Long = System.currentTimeMillis(),
): List<Journey> = departures.filter { journey ->
    val epoch = departureEpoch(journey.expected ?: journey.departure)
    epoch == null || epoch > nowMs - 60_000L
}

internal fun isTrackedJourneyExpired(
    journey: Journey,
    nowMs: Long = System.currentTimeMillis(),
    graceMs: Long = TRACKED_EXPIRY_MS,
): Boolean {
    val explicitArrival = journey.arrival
        ?: journey.calls.lastOrNull()?.time
        ?: journey.legs.lastOrNull { !it.mode.equals("walk", ignoreCase = true) }?.arrival
    val arrivalEpoch = explicitArrival.asEpoch()
        ?: journey.departure.asEpoch()?.let { dep ->
            dep + (journey.durationMinutes?.times(60_000L) ?: 3 * 3_600_000L)
        }
        ?: return false
    return nowMs - arrivalEpoch > graceMs
}

internal fun resolvePlannerStop(
    current: Stop?,
    query: String,
    matches: List<Stop>,
): Stop? {
    if (current != null) return current
    val trimmed = query.trim()
    if (trimmed.isEmpty() || matches.isEmpty()) return null
    val exact = matches.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
    if (exact != null) return exact
    return matches.singleOrNull()
}

internal fun isSchedulePastForToday(
    date: String?,
    time: String?,
    todayDate: String = sydneyDate(),
    nowTime: LocalTime = LocalTime.now(SYDNEY_ZONE),
): Boolean {
    if (time.isNullOrBlank()) return false
    if (date != null && date != todayDate) return false
    val parsed = runCatching { LocalTime.parse(time.trim()) }.getOrNull() ?: return false
    return parsed.isBefore(nowTime.minusMinutes(1))
}

internal fun resolveNextTimetableTime(nextTime: String, requestedTime: String?): String? {
    val trimmed = nextTime.trim()
    if (trimmed.isEmpty()) return null
    val parsed = runCatching { LocalTime.parse(trimmed) }.getOrNull() ?: return null
    if (trimmed == requestedTime?.trim()) {
        if (parsed.hour == 23 && parsed.minute == 59) return null
        return parsed.plusMinutes(1).format(SYDNEY_TIME_FORMAT)
    }
    return parsed.format(SYDNEY_TIME_FORMAT)
}

internal fun mergeTimetableJourneys(
    existing: List<Journey>,
    incoming: List<Journey>,
): List<Journey> {
    val merged = LinkedHashMap<String, Journey>(existing.size + incoming.size)
    existing.forEach { merged[journeyFavoriteKey(it)] = it }
    incoming.forEach { merged[journeyFavoriteKey(it)] = it }
    return merged.values.toList()
}

internal fun mergeUpdatedJourney(current: Journey, updated: Journey): Journey {
    val mergedCalls = when {
        updated.calls.isEmpty() -> current.calls
        current.calls.size <= 2 || updated.calls.size >= current.calls.size -> updated.calls
        else -> {
            val updatesByStop = updated.calls.associateBy { it.stop.id }
            current.calls.map { call ->
                val match = updatesByStop[call.stop.id]
                if (match != null) {
                    call.copy(
                        time = match.time ?: call.time,
                        platform = match.platform ?: call.platform,
                        arrivalPlatform = match.arrivalPlatform ?: call.arrivalPlatform,
                        departurePlatform = match.departurePlatform ?: call.departurePlatform,
                    )
                } else call
            }
        }
    }
    val mergedLegs = when {
        updated.legs.isEmpty() -> current.legs
        current.legs.isEmpty() || updated.legs.size >= current.legs.size -> updated.legs
        else -> current.legs
    }
    return current.copy(
        id = updated.id.ifBlank { current.id },
        status = updated.status.ifBlank { current.status },
        departure = updated.departure ?: current.departure,
        expected = updated.expected ?: current.expected,
        arrival = updated.arrival ?: current.arrival,
        durationMinutes = updated.durationMinutes ?: current.durationMinutes,
        platform = updated.platform ?: current.platform,
        serviceDate = updated.serviceDate ?: current.serviceDate,
        source = updated.source ?: current.source,
        occupancy = updated.occupancy ?: current.occupancy,
        fare = updated.fare ?: current.fare,
        isPeak = updated.isPeak ?: current.isPeak,
        calls = mergedCalls,
        legs = mergedLegs,
        path = updated.path.ifEmpty { current.path },
        destinationStopId = updated.destinationStopId ?: current.destinationStopId,
    )
}

private fun findMatchingJourneyForRefresh(target: Journey, candidates: List<Journey>): Journey? {
    if (candidates.isEmpty()) return null
    val targetKey = journeyFavoriteKey(target)
    candidates.firstOrNull { journeyFavoriteKey(it) == targetKey }?.let { return it }
    if (target.id.isNotBlank()) {
        val byId = candidates.filter { it.id == target.id }
        if (byId.size == 1) return byId.first()
        if (byId.isNotEmpty()) {
            val targetTime = target.departure.asEpoch()
            byId.minByOrNull { cand ->
                val candTime = cand.departure.asEpoch()
                if (targetTime != null && candTime != null) abs(candTime - targetTime) else Long.MAX_VALUE
            }?.let { return it }
        }
    }
    val targetDep = target.departure.asEpoch() ?: target.expected.asEpoch() ?: return null
    return candidates.firstOrNull { cand ->
        val sameLine = cand.line.equals(target.line, ignoreCase = true) ||
            extractLineCode(cand.line, cand.mode.name) == extractLineCode(target.line, target.mode.name)
        val candDep = cand.departure.asEpoch() ?: cand.expected.asEpoch()
        sameLine && candDep != null && abs(candDep - targetDep) <= 180_000L
    }
}

internal fun isFavoriteStaleForDate(journey: Journey, todayDate: String = sydneyDate()): Boolean {
    journey.serviceDate?.takeIf { it.isNotBlank() }?.let { return it != todayDate }
    val depDate = journey.departure?.let { raw ->
        runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(SYDNEY_ZONE).toLocalDate().toString() }
            .getOrNull()
    }
    return depDate != null && depDate != todayDate
}

internal fun normalizeStaleFavorite(journey: Journey, todayDate: String = sydneyDate()): Journey {
    if (!isFavoriteStaleForDate(journey, todayDate)) return journey
    val downgradedStatus = if (journey.status.contains("live", ignoreCase = true)) "Scheduled" else journey.status
    return journey.copy(
        status = downgradedStatus,
        expected = null,
    )
}

internal fun findMatchingTodaysService(favorite: Journey, candidates: List<Journey>): Journey? {
    if (candidates.isEmpty()) return null
    val favLine = extractLineCode(favorite.line, favorite.mode.name)
    val favLocalTime = favorite.departure?.let(::sydneyLocalTimeOf)
    val favDest = favorite.destination.substringBefore(',').trim()

    val matching = candidates.filter { cand ->
        if (cand.mode != favorite.mode) return@filter false
        val candLine = extractLineCode(cand.line, cand.mode.name)
        val lineMatches = cand.line.equals(favorite.line, ignoreCase = true) || candLine.equals(favLine, ignoreCase = true)
        if (!lineMatches) return@filter false
        if (favDest.isNotBlank() && cand.destination.isNotBlank()) {
            val candDest = cand.destination.substringBefore(',').trim()
            if (!candDest.contains(favDest, ignoreCase = true) && !favDest.contains(candDest, ignoreCase = true)) {
                // Still allow if stop IDs match
                val favEndId = favorite.calls.lastOrNull()?.stop?.id
                val candEndId = cand.calls.lastOrNull()?.stop?.id ?: cand.destinationStopId
                if (favEndId.isNullOrBlank() || candEndId.isNullOrBlank() || favEndId != candEndId) {
                    return@filter false
                }
            }
        }
        true
    }
    if (matching.isEmpty()) return null
    if (favLocalTime == null) return matching.firstOrNull()
    return matching.mapNotNull { cand ->
        val candTime = cand.departure?.let(::sydneyLocalTimeOf) ?: return@mapNotNull null
        val diffSeconds = abs(candTime.toSecondOfDay() - favLocalTime.toSecondOfDay())
        if (diffSeconds <= 5 * 60) cand to diffSeconds else null
    }.minByOrNull { it.second }?.first
}

private fun sydneyLocalTimeOf(raw: String): LocalTime? =
    runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(SYDNEY_ZONE).toLocalTime() }
        .recoverCatching { LocalTime.parse(raw) }
        .getOrNull()

internal fun selectEnrichmentDestStop(
    mode: VehicleMode,
    candidates: List<Stop>,
    refLat: Double?,
    refLon: Double?,
): Stop? {
    if (candidates.isEmpty()) return null
    return when (mode) {
        VehicleMode.BUS -> {
            if (refLat != null && refLon != null) {
                candidates.firstOrNull { stop ->
                    val dist = haversineMeters(refLat, refLon, stop.lat, stop.lon)
                    dist != null && dist <= BUS_ENRICH_MAX_DISTANCE_METERS
                } ?: candidates.firstOrNull()
            } else {
                candidates.firstOrNull()
            }
        }
        VehicleMode.TRAIN, VehicleMode.METRO ->
            candidates.firstOrNull { it.isHub || it.name.contains("station", ignoreCase = true) }
                ?: candidates.firstOrNull()
        VehicleMode.FERRY ->
            candidates.firstOrNull { it.name.contains("wharf", ignoreCase = true) || it.isHub }
                ?: candidates.firstOrNull()
        VehicleMode.LIGHT_RAIL ->
            candidates.firstOrNull { it.name.contains("light rail", ignoreCase = true) || it.isHub }
                ?: candidates.firstOrNull()
    }
}

private fun selectEnrichmentCandidate(
    base: Journey,
    options: List<Journey>,
    baseDepEpoch: Long?,
    baseExpEpoch: Long?,
    allowEqualSize: Boolean = false,
): Journey? {
    val candidates = options.filter {
        if (allowEqualSize) it.calls.size >= base.calls.size && it.calls.size >= 2
        else it.calls.size > base.calls.size
    }
    if (candidates.isEmpty()) return null
    val transitLegCount: (Journey) -> Int = { j -> j.legs.count { it.mode != "walk" }.coerceAtLeast(1) }
    val byExactId = candidates
        .filter { candidate ->
            base.id.isNotBlank() && (
                candidate.id == base.id ||
                    candidate.legs.any { !it.mode.equals("walk", ignoreCase = true) && it.tripId == base.id }
                )
        }
        .minWithOrNull(compareBy<Journey>(transitLegCount).thenByDescending { it.calls.size })
    if (byExactId != null) return byExactId

    return candidates
        .filter { candidate ->
            val lineMatches = candidate.line.equals(base.line, ignoreCase = true) ||
                candidate.legs.any { !it.mode.equals("walk", ignoreCase = true) && it.line.equals(base.line, ignoreCase = true) }
            if (!lineMatches) return@filter false
            val candDep = candidate.departure.asEpoch()
            val candExp = candidate.expected.asEpoch() ?: candDep
            val depMatch = baseDepEpoch != null && candDep != null && abs(candDep - baseDepEpoch) <= 180_000L
            val expMatch = baseExpEpoch != null && candExp != null && abs(candExp - baseExpEpoch) <= 180_000L
            when {
                depMatch || expMatch -> true
                !base.departure.isNullOrBlank() -> candidate.departure == base.departure
                else -> false
            }
        }
        .minWithOrNull(compareBy<Journey>(transitLegCount).thenByDescending { it.calls.size })
}

internal fun mergeEnrichedSingleLegJourney(base: Journey, enriched: Journey): Journey {
    val transitLegs = enriched.legs.filter { !it.mode.equals("walk", ignoreCase = true) }
    if (transitLegs.size <= 1) {
        val upgradedId = enriched.id.takeIf { it.isNotBlank() && !it.startsWith("nsw:") } ?: base.id
        return base.copy(
            id = upgradedId,
            calls = enriched.calls,
            platform = base.platform ?: enriched.platform,
            arrival = base.arrival ?: enriched.arrival,
            durationMinutes = base.durationMinutes ?: enriched.durationMinutes,
            source = enriched.source ?: base.source,
            serviceDate = enriched.serviceDate ?: base.serviceDate,
            legs = if (enriched.legs.isNotEmpty()) enriched.legs else base.legs,
            path = enriched.path.ifEmpty { base.path },
        )
    }

    val baseCode = extractLineCode(base.line, base.mode.name)
    val matchedIdx = transitLegs.indexOfFirst { base.id.isNotBlank() && it.tripId == base.id }
        .takeIf { it >= 0 }
        ?: transitLegs.indexOfFirst {
            it.line.equals(base.line, ignoreCase = true) ||
                extractLineCode(it.line, it.mode).equals(baseCode, ignoreCase = true)
        }.takeIf { it >= 0 }
        ?: 0
    val matchedLeg = transitLegs[matchedIdx]
    val trimmedCalls = sliceCallsForTransitLeg(enriched.calls, transitLegs, matchedIdx)
    val upgradedId = matchedLeg.tripId?.takeIf { it.isNotBlank() && !it.startsWith("nsw:") }
        ?: (if (matchedIdx == 0) enriched.id.takeIf { it.isNotBlank() && !it.startsWith("nsw:") } else null)
        ?: base.id

    return base.copy(
        id = upgradedId,
        calls = trimmedCalls.ifEmpty { enriched.calls },
        platform = base.platform ?: matchedLeg.platform ?: enriched.platform,
        arrival = matchedLeg.arrival ?: trimmedCalls.lastOrNull()?.time ?: base.arrival,
        durationMinutes = base.durationMinutes,
        source = matchedLeg.source ?: enriched.source ?: base.source,
        serviceDate = matchedLeg.serviceDate ?: enriched.serviceDate ?: base.serviceDate,
        legs = listOf(matchedLeg),
        path = if (matchedIdx == 0 && trimmedCalls.size <= 2) enriched.path.ifEmpty { base.path } else base.path,
    )
}

private fun sliceCallsForTransitLeg(
    calls: List<Call>,
    transitLegs: List<JourneyLeg>,
    legIndex: Int,
): List<Call> {
    if (calls.isEmpty() || transitLegs.size <= 1) return calls
    if (calls.any { it.isTransfer }) {
        var currentSegment = 0
        val result = mutableListOf<Call>()
        for (call in calls) {
            if (currentSegment == legIndex) {
                result += call
                if (call.isTransfer) {
                    break
                }
            } else if (call.isTransfer) {
                currentSegment += 1
                if (currentSegment == legIndex) {
                    result += call.copy(isTransfer = false, transferToLine = null)
                }
            }
        }
        if (result.isNotEmpty()) return result
    }

    val leg = transitLegs[legIndex]
    val legCode = extractLineCode(leg.line, leg.mode)
    val byLine = calls.filter { call ->
        val callLine = call.line ?: return@filter false
        callLine.equals(leg.line, ignoreCase = true) ||
            extractLineCode(callLine, call.mode?.name ?: leg.mode).equals(legCode, ignoreCase = true)
    }
    if (byLine.isNotEmpty()) return byLine

    val legDep = leg.departure.asEpoch()
    val legArr = leg.arrival.asEpoch()
    if (legDep != null && legArr != null) {
        val byTime = calls.filter { call ->
            val t = call.time.asEpoch() ?: return@filter false
            t in (legDep - 60_000L)..(legArr + 60_000L)
        }
        if (byTime.isNotEmpty()) return byTime
    }
    return calls
}

internal suspend fun fetchDiagramVehicles(
    fetchMode: suspend (VehicleMode, Int) -> VehicleSnapshot,
): Result<VehicleSnapshot> = supervisorScope {
    val trainDeferred = async {
        try {
            Result.success(fetchMode(VehicleMode.TRAIN, DIAGRAM_TRAIN_LIMIT))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(t)
        }
    }
    val metroDeferred = async {
        try {
            Result.success(fetchMode(VehicleMode.METRO, DIAGRAM_METRO_LIMIT))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Exception) {
            currentCoroutineContext().ensureActive()
            Result.failure(t)
        }
    }

    val trainRes = trainDeferred.await()
    val metroRes = metroDeferred.await()
    val trainSnap = trainRes.getOrNull()
    val metroSnap = metroRes.getOrNull()
    if (trainSnap == null && metroSnap == null) {
        val error = trainRes.exceptionOrNull() ?: metroRes.exceptionOrNull()
            ?: IllegalStateException("Diagram vehicles could not be loaded.")
        return@supervisorScope Result.failure(error)
    }

    val merged = LinkedHashMap<String, Vehicle>()
    trainSnap?.vehicles?.forEach { merged[vehicleKey(it)] = it }
    metroSnap?.vehicles?.forEach { merged[vehicleKey(it)] = it }

    val unavailable = buildList {
        trainSnap?.unavailableFeeds?.let(::addAll)
        metroSnap?.unavailableFeeds?.let(::addAll)
        if (trainSnap == null) add("sydneytrains")
        if (metroSnap == null) add("metro")
    }.distinct()

    val fetchedAt = listOfNotNull(trainSnap?.fetchedAt, metroSnap?.fetchedAt).maxOrNull()
    val allSucceededAreStale = (trainSnap == null || trainSnap.isStaleCache) &&
        (metroSnap == null || metroSnap.isStaleCache) &&
        (trainSnap?.isStaleCache == true || metroSnap?.isStaleCache == true)
    val cacheError = listOfNotNull(trainSnap?.cacheError, metroSnap?.cacheError).firstOrNull()

    Result.success(
        VehicleSnapshot(
            vehicles = merged.values.toList(),
            fetchedAt = fetchedAt,
            unavailableFeeds = unavailable,
            isStaleCache = allSucceededAreStale,
            cacheError = cacheError,
        ),
    )
}

internal fun alertsForSavedTrips(
    alerts: List<ServiceAlert>,
    favorites: List<Journey>,
    savedCommutes: List<SavedCommute>,
    notificationsEnabled: Boolean,
): List<ServiceAlert> {
    if (!notificationsEnabled || alerts.isEmpty()) return emptyList()
    if (favorites.isEmpty() && savedCommutes.isEmpty()) return emptyList()

    val favoriteLines = HashSet<String>()
    for (fav in favorites) {
        extractLineCode(fav.line, fav.mode.name).takeIf { it.isNotBlank() }?.let { favoriteLines.add(it.uppercase()) }
        fav.line.trim().takeIf { it.isNotBlank() }?.let { favoriteLines.add(it.uppercase()) }
        fav.legs.filter { !it.mode.equals("walk", ignoreCase = true) }.forEach { leg ->
            extractLineCode(leg.line, leg.mode).takeIf { it.isNotBlank() }?.let { favoriteLines.add(it.uppercase()) }
            leg.line.trim().takeIf { it.isNotBlank() }?.let { favoriteLines.add(it.uppercase()) }
        }
    }

    val commuteModes = HashSet<VehicleMode>()
    for (commute in savedCommutes) {
        val originModes = (commute.origin.modes + listOfNotNull(commute.origin.mode ?: inferStopModeFromName(commute.origin.name, commute.origin.id))).toSet()
        val destModes = (commute.destination.modes + listOfNotNull(commute.destination.mode ?: inferStopModeFromName(commute.destination.name, commute.destination.id))).toSet()
        val shared = when {
            originModes.isNotEmpty() && destModes.isNotEmpty() -> originModes.intersect(destModes)
            originModes.isNotEmpty() -> originModes
            else -> destModes
        }
        commuteModes.addAll(shared)
    }

    return alerts.filter { alert ->
        alert.lines.any { rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) return@any false
            val upper = trimmed.uppercase()
            val code = extractLineCode(trimmed, "").uppercase()
            if (upper in favoriteLines || code in favoriteLines) return@any true
            val alertMode = inferAlertLineMode(trimmed, code)
            alertMode != null && alertMode in commuteModes
        }
    }
}

private fun inferAlertLineMode(rawLine: String, code: String): VehicleMode? {
    val upper = code.uppercase()
    val lower = rawLine.lowercase()
    return when {
        upper.matches(Regex("^T[1-9]$")) || upper in setOf("BMT", "CCN", "SCO", "SHL", "HUN", "TRAINS") ||
            lower.contains("train") || lower.contains("blue mountains") || lower.contains("central coast") ||
            lower.contains("south coast") || lower.contains("hunter") || lower.contains("southern highlands") -> VehicleMode.TRAIN
        upper.matches(Regex("^M\\d+$")) || upper == "METRO" || lower.contains("metro") -> VehicleMode.METRO
        upper.matches(Regex("^L[1-4]$")) || upper == "NLR" || lower.contains("light rail") -> VehicleMode.LIGHT_RAIL
        upper.matches(Regex("^F(?:10|[1-9])$")) || upper in setOf("MFF", "STKN") ||
            lower.contains("ferry") || lower.contains("ferries") -> VehicleMode.FERRY
        upper == "B1" || upper.matches(Regex("^N\\d+[A-Z]?$")) || upper.matches(Regex("^\\d+[A-Z]?$")) ||
            lower.contains("bus") || lower.contains("nightride") -> VehicleMode.BUS
        else -> null
    }
}

internal fun haversineMeters(lat1: Double, lon1: Double, lat2: Double?, lon2: Double?): Double? {
    if (lat2 == null || lon2 == null) return null
    val earthRadiusMeters = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
        sin(dLon / 2) * sin(dLon / 2)
    return 2 * earthRadiusMeters * atan2(sqrt(a), sqrt(1 - a))
}

internal fun rankNearbyStops(rawStops: List<Stop>, userLat: Double, userLon: Double): List<Stop> {
    val seen = HashSet<String>()
    val normalized = rawStops
        .filterNot { isNonStopId(it.id) }
        .filter { seen.add(it.id) }
        .map { stop ->
            val distance = stop.distanceMeters
                ?: haversineMeters(userLat, userLon, stop.lat, stop.lon)?.roundToInt()
            val inferredHub = stop.isHub || isNearbyHubStop(stop)
            stop.copy(distanceMeters = distance, isHub = inferredHub)
        }
    val byDistance = compareBy<Stop>({ it.distanceMeters ?: Int.MAX_VALUE }, { it.name })
    val hubs = normalized.filter { it.isHub }.sortedWith(byDistance)
    val buses = normalized.filterNot { it.isHub }.sortedWith(byDistance)
    return if (hubs.isNotEmpty()) {
        hubs.take(4) + buses.take(2)
    } else {
        buses.take(5)
    }
}

private fun isNearbyHubStop(stop: Stop): Boolean {
    val lower = stop.name.lowercase()
    val isStreetStop = NEARBY_STREET_STOP_REGEX.containsMatchIn(lower) || stop.id.startsWith("G", ignoreCase = true)
    if (isStreetStop) return false
    if (stop.mode != null && stop.mode != VehicleMode.BUS) return true
    if (stop.modes.any { it != VehicleMode.BUS }) return true
    return lower.contains("station") ||
        lower.contains("wharf") ||
        lower.contains("light rail") ||
        lower.contains("interchange")
}

internal fun padViewport(viewport: MapViewport, factor: Double = VIEWPORT_PAD_FACTOR): MapViewport {
    val halfLat = ((viewport.maxLat - viewport.minLat) / 2.0 * factor).coerceAtLeast(0.005)
    val halfLon = ((viewport.maxLon - viewport.minLon) / 2.0 * factor).coerceAtLeast(0.005)
    return MapViewport(
        minLat = (viewport.centerLat - halfLat).coerceIn(-90.0, 90.0),
        maxLat = (viewport.centerLat + halfLat).coerceIn(-90.0, 90.0),
        minLon = (viewport.centerLon - halfLon).coerceIn(-180.0, 180.0),
        maxLon = (viewport.centerLon + halfLon).coerceIn(-180.0, 180.0),
        zoom = viewport.zoom,
    )
}

internal fun shouldFetchViewportVehicles(
    visible: MapViewport,
    lastVisible: MapViewport?,
    lastFetchedPadded: MapViewport?,
    lastFetchedAt: Long,
    lastMode: VehicleMode?,
    currentMode: VehicleMode?,
    nowMs: Long,
): Boolean {
    if (lastFetchedPadded == null || lastVisible == null || lastFetchedAt <= 0L || lastMode != currentMode) {
        return true
    }
    val age = nowMs - lastFetchedAt
    val contained = visible.minLat >= lastFetchedPadded.minLat &&
        visible.maxLat <= lastFetchedPadded.maxLat &&
        visible.minLon >= lastFetchedPadded.minLon &&
        visible.maxLon <= lastFetchedPadded.maxLon
    if (contained && age in 0 until VEHICLES_COOLDOWN_MS) {
        return false
    }
    val spanLat = (lastVisible.maxLat - lastVisible.minLat).coerceAtLeast(1e-5)
    val spanLon = (lastVisible.maxLon - lastVisible.minLon).coerceAtLeast(1e-5)
    val centerShiftLat = abs(visible.centerLat - lastVisible.centerLat) / spanLat
    val centerShiftLon = abs(visible.centerLon - lastVisible.centerLon) / spanLon
    val zoomDelta = abs(visible.zoom - lastVisible.zoom)
    val minorMove = centerShiftLat < 0.25 && centerShiftLon < 0.25 && zoomDelta < 0.5
    if (minorMove) return false
    return true
}

internal fun isTrackable(journey: Journey): Boolean =
    journey.id.isNotBlank() && !journey.status.equals("cancelled", ignoreCase = true)

private fun journeyKey(journey: Journey): String = journeyFavoriteKey(journey)

private val TRAIN_STATION_ID_REGEX = Regex("^2\\d{5}$")
private const val STALE_VEHICLE_MS = 30 * 60_000L

private fun filterFreshVehicles(
    vehicles: List<Vehicle>,
    nowMs: Long = System.currentTimeMillis(),
): List<Vehicle> {
    val cutoff = nowMs - STALE_VEHICLE_MS
    val fresh = vehicles.filter { it.observedAt == null || it.observedAt >= cutoff }
    return if (fresh.isNotEmpty()) fresh else vehicles
}

private fun vehicleKey(vehicle: Vehicle) = "${vehicle.source}:${vehicle.id}"

internal fun activeTransitLeg(journey: Journey, nowMs: Long = System.currentTimeMillis()): JourneyLeg? {
    val transitLegs = journey.legs.filter { !it.mode.equals("walk", ignoreCase = true) }
    if (transitLegs.isEmpty()) return null
    if (transitLegs.size == 1) return transitLegs.first()
    var activeIdx = 0
    for (i in 0 until transitLegs.lastIndex) {
        val legEnd = transitLegs[i].arrival.asEpoch()
        val nextStart = transitLegs[i + 1].departure.asEpoch()
        val handoffMs = legEnd ?: nextStart?.minus(120_000L)
        if (handoffMs != null && nowMs >= handoffMs) {
            activeIdx = i + 1
        }
    }
    return transitLegs[activeIdx]
}

internal fun matchingVehicle(
    journey: Journey,
    vehicles: List<Vehicle>,
    nowMs: Long = System.currentTimeMillis(),
): Vehicle? {
    val transitLegs = journey.legs.filter { !it.mode.equals("walk", ignoreCase = true) }
    val activeLeg = activeTransitLeg(journey, nowMs)
    val activeIdx = if (activeLeg != null) transitLegs.indexOf(activeLeg) else 0

    val targetTripId = when {
        activeLeg != null && activeIdx > 0 -> activeLeg.tripId?.takeIf { it.isNotBlank() }.orEmpty()
        activeLeg != null -> activeLeg.tripId?.takeIf { it.isNotBlank() } ?: journey.id
        else -> journey.id
    }
    if (targetTripId.isBlank()) return null

    val targetMode = activeLeg?.let { parseModeStringOrNull(it.mode) } ?: journey.mode
    val targetSource = activeLeg?.source?.takeIf { it.isNotBlank() } ?: journey.source
    val targetServiceDate = activeLeg?.serviceDate?.takeIf { it.isNotBlank() } ?: journey.serviceDate
    val targetDeparture = activeLeg?.departure ?: journey.departure
    val targetEndTime = activeLeg?.arrival ?: journey.calls.lastOrNull()?.time
    val strictSource = targetMode == VehicleMode.TRAIN || targetMode == VehicleMode.BUS

    return vehicles.filter { vehicle ->
        vehicle.tripId == targetTripId &&
            vehicle.mode == targetMode &&
            (!strictSource || targetSource == null || vehicle.source == targetSource) &&
            serviceTimeMatches(targetServiceDate, targetDeparture, targetEndTime, vehicle)
    }.singleOrNull()
}

internal fun previousSydneyDate(dateStr: String): String? =
    runCatching { LocalDate.parse(dateStr).minusDays(1).toString() }.getOrNull()

internal fun isEarlyMorningSydney(departureStr: String?): Boolean {
    if (departureStr.isNullOrBlank()) return false
    val time = sydneyLocalTimeOf(departureStr) ?: return false
    return time.hour in 0..4
}

private fun serviceTimeMatches(
    effectiveServiceDate: String?,
    effectiveDeparture: String?,
    effectiveEndTime: String?,
    vehicle: Vehicle,
): Boolean {
    if (effectiveServiceDate == null) return true
    if (vehicle.serviceDate != null) {
        if (vehicle.serviceDate == effectiveServiceDate) return true
        val prevDate = previousSydneyDate(effectiveServiceDate)
        if (prevDate != null &&
            vehicle.serviceDate == prevDate &&
            isEarlyMorningSydney(effectiveDeparture) &&
            withinTripTimeWindow(vehicle.observedAt, effectiveDeparture, effectiveEndTime)
        ) {
            return true
        }
        return false
    }
    return withinTripTimeWindow(vehicle.observedAt, effectiveDeparture, effectiveEndTime)
}

private fun withinTripTimeWindow(
    observedAt: Long?,
    departureStr: String?,
    endTimeStr: String?,
): Boolean {
    val report = observedAt ?: return false
    val start = departureStr.asEpoch() ?: return false
    val end = endTimeStr.asEpoch()?.coerceAtLeast(start) ?: (start + 10_800_000L)
    return report in (start - 5_400_000L)..(end + 1_800_000L)
}

private fun String?.asEpoch(): Long? = this?.let { raw ->
    runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(raw).toEpochMilli() }
        .getOrNull()
}

internal suspend fun <T> request(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    currentCoroutineContext().ensureActive()
    Result.failure(failure)
}

private fun Throwable?.readable(fallback: String): String {
    if (this == null) return fallback
    val msg = message?.trim().orEmpty()
    val cause = cause
    return when {
        this is SocketTimeoutException || cause is SocketTimeoutException ||
            msg.contains("SocketTimeoutException", ignoreCase = true) ||
            msg.contains("timed out", ignoreCase = true) ||
            msg.contains("timeout", ignoreCase = true) ->
            "The server took too long to respond. Tap Retry to try again."
        this is ConnectException || cause is ConnectException ||
            this is UnknownHostException || cause is UnknownHostException ||
            msg.contains("ConnectException", ignoreCase = true) ||
            msg.contains("UnknownHostException", ignoreCase = true) ||
            msg.contains("Could not connect to the Next Signal server", ignoreCase = true) ||
            msg.contains("Failed to connect", ignoreCase = true) ||
            msg.contains("Unable to resolve host", ignoreCase = true) ->
            "Can't reach Next Signal right now. Check your internet connection and try again."
        Regex("\\bHTTP\\s*5\\d\\d\\b", RegexOption.IGNORE_CASE).containsMatchIn(msg) ||
            Regex("\\b5\\d\\d\\s*(error|bad gateway|service unavailable|internal server)", RegexOption.IGNORE_CASE).containsMatchIn(msg) ->
            "Live transport data is temporarily unavailable. Please try again in a moment."
        msg.isNotBlank() -> msg
        else -> fallback
    }
}
