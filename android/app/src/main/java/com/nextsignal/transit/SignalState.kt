package com.nextsignal.transit

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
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
private const val ALERTS_TTL_MS = 60_000L
private const val NEARBY_BUS_COOLDOWN_MS = 300_000L
private const val CAMERA_IDLE_DEBOUNCE_MS = 500L
private const val VIEWPORT_PAD_FACTOR = 1.25
private const val DEFAULT_VEHICLE_LIMIT = 120
private const val DEFAULT_SYDNEY_MIN_LAT = -34.3
private const val DEFAULT_SYDNEY_MAX_LAT = -33.4
private const val DEFAULT_SYDNEY_MIN_LON = 150.5
private const val DEFAULT_SYDNEY_MAX_LON = 151.5
private const val MAX_TRACKED_CACHE_KEYS = 50

private val SYDNEY_ZONE = ZoneId.of("Australia/Sydney")
private fun sydneyDate() = LocalDate.now(SYDNEY_ZONE).toString()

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
    private var lastDeparturesFetchedAt: Long = 0L
    private var forceNextDepartures: Boolean = false

    private var lastVehiclesFetchedAt: Long = 0L
    private var lastVehiclesMode: VehicleMode? = null
    private var lastVehiclesTripId: String? = null
    private var lastVisibleViewport: MapViewport? = null
    private var lastFetchedPaddedViewport: MapViewport? = null
    private var forceNextVehicles: Boolean = false

    private var lastAlertsFetchedAt: Long = 0L
    private val nearbyBusAttemptedAt = mutableMapOf<String, Long>()
    private val enrichedJourneys = LinkedHashMap<String, Journey>()

    enum class Lookup { STATION, ORIGIN, DESTINATION }

    var onboarded by mutableStateOf(repository.isOnboarded())
        private set
    var alerts by mutableStateOf<List<ServiceAlert>>(emptyList())
        private set
    var alertsLoading by mutableStateOf(false)
        private set
    var alertsError by mutableStateOf<String?>(null)
        private set
    var nearbyBusDepartures by mutableStateOf<List<Journey>>(emptyList())
        private set

    var station by mutableStateOf(repository.lastStation() ?: central)
        private set
    var stationQuery by mutableStateOf("")
        private set
    var stationMatches by mutableStateOf(emptyList<Stop>())
        private set
    var departures by mutableStateOf(if (station.id.isEmpty()) emptyList() else repository.cachedDepartures(station.id))
        private set
    var nearbyMatches by mutableStateOf(emptyList<Stop>())
        private set
    var nearbyLoading by mutableStateOf(false)
        private set
    var overviewEnabled by mutableStateOf(false)
        private set
    var departuresLoading by mutableStateOf(false)
        private set
    var departuresError by mutableStateOf<String?>(null)
        private set

    var origin by mutableStateOf<Stop?>(station.takeIf { it.id.isNotEmpty() })
        private set
    var destination by mutableStateOf<Stop?>(null)
        private set
    var originQuery by mutableStateOf(station.name)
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
    var trackedJourney by mutableStateOf<Journey?>(null)
        private set
    var vehicleFilter by mutableStateOf<VehicleMode?>(null)
        private set
    var vehicleSnapshot by mutableStateOf(VehicleSnapshot(emptyList()))
        private set
    var selectedVehicleId by mutableStateOf<String?>(null)
        private set
    var focusedVehicle by mutableStateOf<Vehicle?>(null)
        private set
    var vehicleError by mutableStateOf<String?>(null)
        private set
    var mapViewport by mutableStateOf<MapViewport?>(null)
        private set

    var timetable by mutableStateOf(Timetable(station, sydneyDate(), emptyList()))
        private set
    var timetableLoading by mutableStateOf(false)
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

    val selectedVehicle: Vehicle?
        get() {
            val journey = trackedJourney
            if (journey != null) return matchingVehicle(journey, vehicleSnapshot.vehicles)
            focusedVehicle?.let { return it }
            val byMode = vehicleSnapshot.vehicles.filter { vehicleFilter == null || it.mode == vehicleFilter }
            val fresh = filterFreshVehicles(byMode)
            val requested = selectedVehicleId
            return if (requested == null) fresh.firstOrNull()
            else fresh.firstOrNull { vehicleKey(it) == requested } ?: byMode.firstOrNull { vehicleKey(it) == requested }
        }

    fun completeOnboarding() {
        onboarded = true
        repository.setOnboarded(true)
    }

    fun reopenOnboarding() {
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
        if (vehicleSnapshot.vehicles.isNotEmpty() && (now - lastVehiclesFetchedAt) in 0 until 30_000L) {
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
                if (page != NextScreen.LIVE && trackedJourney == null && overviewEnabled) {
                    vehicleSnapshot = loaded.copy(vehicles = filterFreshVehicles(loaded.vehicles))
                    lastVehiclesFetchedAt = System.currentTimeMillis()
                    lastVehiclesMode = VehicleMode.TRAIN
                    lastVehiclesTripId = null
                    lastVisibleViewport = null
                    lastFetchedPaddedViewport = null
                }
            }
        }
    }

    fun open(page: NextScreen) {
        if (page == this.page) return
        backStack.addLast(this.page to selectedTab)
        this.page = page
        if (page in primaryScreens) selectedTab = page
        canGoBack = true
        if (page == NextScreen.ALERTS) loadAlerts(force = false)
        applyPolling()
    }

    fun tab(screen: NextScreen) {
        backStack.clear()
        page = screen
        selectedTab = screen
        canGoBack = false
        if (screen == NextScreen.ALERTS) loadAlerts(force = false)
        applyPolling()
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
            Lookup.ORIGIN -> { originQuery = value; origin = null }
            Lookup.DESTINATION -> { destinationQuery = value; destination = null }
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
            Lookup.ORIGIN -> { originQuery = ""; origin = null }
            Lookup.DESTINATION -> { destinationQuery = ""; destination = null }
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
            Lookup.STATION -> applyStationSelection(value, clearNearby = true)
            Lookup.ORIGIN -> { origin = value; originQuery = value.name }
            Lookup.DESTINATION -> { destination = value; destinationQuery = value.name }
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
            departures = repository.cachedDepartures(value.id)
            nearbyBusDepartures = emptyList()
            nearbyBusStationId = null
            nearbyBusJob?.cancel()
            departuresError = null
            lastDeparturesFetchedAt = 0L
            forceNextDepartures = true
            departurePoll?.cancel()
            departurePoll = null
        }
        applyPolling()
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
        lookupJobs.remove(Lookup.ORIGIN)?.cancel()
        lookupJobs.remove(Lookup.DESTINATION)?.cancel()
    }

    fun schedule(date: String?, time: String?, arrive: Boolean) {
        departureDate = date
        departureTime = time
        arriveBy = arrive
    }

    fun trackSeftonShortcut() {
        select(Lookup.ORIGIN, sefton)
        select(Lookup.DESTINATION, central)
        schedule(null, null, false)
        plan(direct = true)
    }

    fun plan(direct: Boolean = false) {
        val from = origin ?: return
        val to = destination ?: return
        if (from.id == to.id) {
            message = "Choose different departure and arrival stops."
            return
        }
        journeyJob?.cancel()
        autoTrack = direct
        journeyError = null
        journeyResults = emptyList()
        journeyLoading = true
        open(NextScreen.RESULTS)
        journeyJob = viewModelScope.launch {
            val response = request { repository.journeys(from.id, to.id, departureDate, departureTime, arriveBy) }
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
        service = journey
        open(NextScreen.SERVICE)
    }

    fun track(journey: Journey) {
        val previousMode = vehicleFilter
        val cachedEnriched = if (journey.calls.size <= 2 && journey.id.isNotBlank()) {
            enrichedJourneys[journey.id]
        } else null
        val initial = cachedEnriched ?: journey
        trackedJourney = initial
        vehicleFilter = initial.mode
        selectedVehicleId = null
        focusedVehicle = null
        vehicleError = null
        overviewEnabled = false
        if (previousMode != initial.mode && previousMode != null) {
            vehicleSnapshot = VehicleSnapshot(emptyList())
        }
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = false)
        open(NextScreen.LIVE)
        applyPolling()
        if (initial.calls.size <= 2 && initial.destination.isNotBlank()) {
            enrichTrackedJourney(journey)
        }
    }

    private fun enrichTrackedJourney(base: Journey) {
        enrichJob?.cancel()
        val fromId = base.calls.firstOrNull()?.stop?.id?.ifBlank { null } ?: station.id
        if (fromId.isBlank()) return
        val isCityCircle = base.destination.contains("city circle", ignoreCase = true)
        val rawDest = base.destination
            .substringBefore(',')
            .replace(Regex("\\s+-\\s+to\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+via\\s+.*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\([^)]*\\)\\s*"), " ")
            .replace(Regex("\\b(?:all stops|limited stops|city circle|SC)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+(?:Station|Stn)$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("^City\\s+(?=[A-Z])", RegexOption.IGNORE_CASE), "")
            .trim()
        val destQuery = when {
            rawDest.isNotBlank() -> rawDest
            isCityCircle -> if (fromId == "200020" || station.name.contains("circular quay", ignoreCase = true)) "Museum" else "Circular Quay"
            else -> ""
        }
        if (destQuery.isBlank()) return
        val baseDepEpoch = base.departure.asEpoch() ?: base.expected.asEpoch()
        val baseExpEpoch = base.expected.asEpoch() ?: baseDepEpoch
        val sydneyZone = ZoneId.of("Australia/Sydney")
        val queryDateTime = baseDepEpoch?.let {
            Instant.ofEpochMilli((it - 180_000L).coerceAtLeast(0L)).atZone(sydneyZone)
        }
        val queryDate = queryDateTime?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
        val queryTime = queryDateTime?.format(DateTimeFormatter.ofPattern("HH:mm"))
        enrichJob = viewModelScope.launch {
            val destCandidates = request { repository.stops(destQuery) }
                .getOrDefault(emptyList())
                .filterNot { isNonStopId(it.id) || it.id == fromId }
            val destStop = destCandidates.firstOrNull { stop ->
                when (base.mode) {
                    VehicleMode.TRAIN, VehicleMode.METRO -> stop.isHub || stop.name.contains("station", ignoreCase = true)
                    VehicleMode.FERRY -> stop.name.contains("wharf", ignoreCase = true) || stop.isHub
                    VehicleMode.LIGHT_RAIL -> stop.name.contains("light rail", ignoreCase = true) || stop.isHub
                    VehicleMode.BUS -> true
                }
            } ?: destCandidates.firstOrNull() ?: return@launch
            val options = request {
                repository.journeys(
                    from = fromId,
                    to = destStop.id,
                    date = queryDate,
                    time = queryTime,
                    mode = base.mode,
                )
            }.getOrDefault(emptyList())
            val candidates = options.filter { candidate ->
                candidate.calls.size > base.calls.size
            }
            if (candidates.isEmpty()) return@launch
            val transitLegCount: (Journey) -> Int = { j -> j.legs.count { it.mode != "walk" }.coerceAtLeast(1) }
            val byExactId = candidates
                .filter { base.id.isNotBlank() && it.id == base.id }
                .minWithOrNull(compareBy<Journey>(transitLegCount).thenByDescending { it.calls.size })
            val byLineAndTime = candidates
                .filter { candidate ->
                    val firstLine = candidate.legs.firstOrNull { it.mode != "walk" }?.line ?: candidate.line
                    val lineMatches = firstLine.equals(base.line, ignoreCase = true) ||
                        candidate.line.equals(base.line, ignoreCase = true)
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
            val enriched = byExactId ?: byLineAndTime ?: return@launch
            val upgradedId = if (enriched.id.isNotBlank() && !enriched.id.startsWith("nsw:")) {
                enriched.id
            } else base.id
            val idChanged = upgradedId != base.id
            val merged = base.copy(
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
            if (base.id.isNotBlank()) {
                if (enrichedJourneys.size >= MAX_TRACKED_CACHE_KEYS) {
                    enrichedJourneys.keys.firstOrNull()?.let { enrichedJourneys.remove(it) }
                }
                enrichedJourneys[base.id] = merged
                if (upgradedId != base.id) enrichedJourneys[upgradedId] = merged
            }
            if (trackedJourney?.id == base.id) {
                trackedJourney = merged
            }
            if (service?.id == base.id) {
                service = service?.copy(
                    id = upgradedId,
                    calls = enriched.calls,
                    platform = service?.platform ?: enriched.platform,
                    arrival = service?.arrival ?: enriched.arrival,
                    durationMinutes = service?.durationMinutes ?: enriched.durationMinutes,
                    source = enriched.source ?: service?.source,
                    serviceDate = enriched.serviceDate ?: service?.serviceDate,
                    legs = if (enriched.legs.isNotEmpty()) enriched.legs else service?.legs.orEmpty(),
                    path = enriched.path.ifEmpty { service?.path.orEmpty() },
                )
            }
            if (idChanged && page == NextScreen.LIVE && trackedJourney?.id == upgradedId) {
                forceNextVehicles = true
                resetPositionPoll(clearSnapshot = false)
                applyPolling()
            }
        }
    }

    fun filter(mode: VehicleMode?) {
        if (trackedJourney != null && mode != trackedJourney?.mode) {
            trackedJourney = null
            overviewEnabled = true
        }
        if (vehicleFilter == mode) return
        vehicleFilter = mode
        selectedVehicleId = null
        focusedVehicle = null
        forceNextVehicles = true
        resetPositionPoll(clearSnapshot = true)
        applyPolling()
    }

    fun enableOverview() {
        trackedJourney = null
        selectedVehicleId = null
        focusedVehicle = null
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

        val nextViewport = MapViewport(minLat = minLat, maxLat = maxLat, minLon = minLon, maxLon = maxLon, zoom = zoom)
        mapViewport = nextViewport

        if (page != NextScreen.LIVE || !overviewEnabled || trackedJourney != null) return
        if (vehicleFilter in setOf(VehicleMode.METRO, VehicleMode.FERRY, VehicleMode.LIGHT_RAIL)) return

        cameraIdleJob?.cancel()
        cameraIdleJob = viewModelScope.launch {
            delay(CAMERA_IDLE_DEBOUNCE_MS)
            val now = System.currentTimeMillis()
            val shouldFetch = shouldFetchViewportVehicles(
                visible = nextViewport,
                lastVisible = lastVisibleViewport,
                lastFetchedPadded = lastFetchedPaddedViewport,
                lastFetchedAt = lastVehiclesFetchedAt,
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
        }
    }

    fun findNearby() {
        if (nearbyLoading) return
        nearbyLoading = true
        viewModelScope.launch {
            request {
                val (lat, lon) = nearbyLocation(getApplication<Application>())
                lat to lon to repository.nearbyStops(lat, lon)
            }.onSuccess { (coords, raw) ->
                val (lat, lon) = coords
                val ranked = rankNearbyStops(raw, lat, lon)
                nearbyMatches = ranked
                val closest = ranked.firstOrNull()
                if (closest != null) {
                    applyStationSelection(closest, clearNearby = false)
                } else {
                    message = "No nearby stops found. Search by name to continue."
                }
            }.onFailure { message = it.readable("Location is unavailable. Search for a station instead.") }
            nearbyLoading = false
        }
    }

    fun locationDenied() { message = "Location is off. You can search for a station by name." }

    fun choose(vehicle: Vehicle) {
        val journey = trackedJourney
        if (journey != null && matchingVehicle(journey, listOf(vehicle)) == null) trackedJourney = null
        selectedVehicleId = vehicleKey(vehicle)
        if (trackedJourney == null) {
            focusedVehicle = vehicle
        }
    }

    fun clearVehicleFocus() {
        focusedVehicle = null
    }

    fun setHomeAndWork(home: Stop, work: Stop?) {
        repository.rememberHomeStation(home)
        select(Lookup.STATION, home)
        if (work != null) {
            repository.rememberWorkStation(work)
            workStation = work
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

    fun addCommute(label: String, from: Stop, to: Stop) {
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
        timetable = Timetable(stop, sydneyDate(), emptyList())
        open(NextScreen.TIMETABLE)
        loadTimetable(timetable.date)
    }

    fun loadTimetable(date: String) {
        timetableJob?.cancel()
        val stop = timetable.station
        val saved = savedTimetables.firstOrNull { it.station.id == stop.id && it.date == date }
        timetable = saved ?: Timetable(stop, date, emptyList())
        timetableOffline = saved != null
        timetableError = null
        timetableLoading = true
        timetableJob = viewModelScope.launch {
            val response = request { repository.timetable(stop.id, date) }
            response.onSuccess {
                timetable = it
                timetableOffline = false
            }.onFailure {
                timetableError = it.readable("The timetable could not be loaded.")
            }
            timetableLoading = false
        }
    }

    fun reopenTimetable(saved: Timetable) {
        timetableJob?.cancel()
        timetable = saved
        timetableLoading = false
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
        repository.removeTimetable(value.station.id, value.date)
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
                    val age = now - lastDeparturesFetchedAt
                    if (!forceNextDepartures &&
                        lastDeparturesStationId == stop.id &&
                        departures.isNotEmpty() &&
                        age in 0 until DEPARTURES_COOLDOWN_MS
                    ) {
                        departuresLoading = false
                        delay((DEPARTURES_POLL_MS - age).coerceAtLeast(1_000L))
                        continue
                    }
                    forceNextDepartures = false
                    request { repository.departures(stop.id) }.onSuccess {
                        departures = it
                        departuresError = null
                        lastDeparturesStationId = stop.id
                        lastDeparturesFetchedAt = System.currentTimeMillis()
                        maybeLoadNearbyBusAlternatives(stop, it)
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
                    val activeTripId = trackedJourney?.id
                    val activeMode = vehicleFilter
                    val now = System.currentTimeMillis()
                    val age = now - lastVehiclesFetchedAt
                    if (!forceNextVehicles &&
                        lastVehiclesMode == activeMode &&
                        lastVehiclesTripId == activeTripId &&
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
                    val visible = if (activeTripId == null && !isSmallSydneyWideMode) mapViewport else null
                    val padded = visible?.let { padViewport(it, VIEWPORT_PAD_FACTOR) }
                    request {
                        if (activeTripId != null) {
                            repository.vehicles(tripId = activeTripId, mode = activeMode)
                        } else {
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
                    }.onSuccess {
                        val snapshot = if (activeTripId == null) {
                            it.copy(vehicles = filterFreshVehicles(it.vehicles))
                        } else it
                        vehicleSnapshot = snapshot
                        lastVehiclesFetchedAt = System.currentTimeMillis()
                        lastVehiclesMode = activeMode
                        lastVehiclesTripId = activeTripId
                        if (activeTripId == null) {
                            lastVisibleViewport = visible
                            lastFetchedPaddedViewport = padded
                        }
                        focusedVehicle?.let { current ->
                            val key = vehicleKey(current)
                            focusedVehicle = snapshot.vehicles.firstOrNull { vehicleKey(it) == key } ?: current
                        }
                        vehicleError = null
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

private fun journeyKey(journey: Journey): String =
    journey.id.ifBlank { "${journey.line}|${journey.departure}|${journey.destination}" }

private val TRAIN_STATION_ID_REGEX = Regex("^2\\d{5}$")
private const val STALE_VEHICLE_MS = 30 * 60_000L

private fun filterFreshVehicles(vehicles: List<Vehicle>): List<Vehicle> {
    val cutoff = System.currentTimeMillis() - STALE_VEHICLE_MS
    val fresh = vehicles.filter { it.observedAt == null || it.observedAt >= cutoff }
    return if (fresh.isNotEmpty()) fresh else vehicles
}

private fun vehicleKey(vehicle: Vehicle) = "${vehicle.source}:${vehicle.id}"

internal fun matchingVehicle(journey: Journey, vehicles: List<Vehicle>): Vehicle? {
    if (journey.id.isBlank()) return null
    val strictSource = journey.mode == VehicleMode.TRAIN || journey.mode == VehicleMode.BUS
    return vehicles.filter { vehicle ->
        vehicle.tripId == journey.id &&
            vehicle.mode == journey.mode &&
            (!strictSource || journey.source == null || vehicle.source == journey.source) &&
            serviceTimeMatches(journey, vehicle)
    }.singleOrNull()
}

private fun serviceTimeMatches(journey: Journey, vehicle: Vehicle): Boolean {
    if (journey.serviceDate == null) return true
    if (vehicle.serviceDate != null) return vehicle.serviceDate == journey.serviceDate
    val report = vehicle.observedAt ?: return false
    val start = journey.departure.asEpoch() ?: return false
    val end = journey.calls.lastOrNull()?.time.asEpoch()?.coerceAtLeast(start) ?: (start + 10_800_000L)
    return report in (start - 5_400_000L)..(end + 1_800_000L)
}

private fun String?.asEpoch(): Long? = this?.let { raw ->
    runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(raw).toEpochMilli() }
        .getOrNull()
}

private suspend fun <T> request(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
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
