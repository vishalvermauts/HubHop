package com.nextsignal.transit

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.URL
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

enum class VehicleMode { TRAIN, METRO, LIGHT_RAIL, FERRY, BUS }

data class Stop(
    val id: String,
    val name: String,
    val lat: Double? = null,
    val lon: Double? = null,
    val mode: VehicleMode? = null,
    val modes: List<VehicleMode> = emptyList(),
    val distanceMeters: Int? = null,
    val isHub: Boolean = false,
)

data class Call(
    val stop: Stop,
    val time: String? = null,
    val line: String? = null,
    val platform: String? = null,
    val arrivalPlatform: String? = null,
    val departurePlatform: String? = null,
    val isTransfer: Boolean = false,
    val transferToLine: String? = null,
    val mode: VehicleMode? = null,
)

data class JourneyLeg(
    val mode: String,
    val line: String,
    val from: String? = null,
    val to: String? = null,
    val departure: String? = null,
    val arrival: String? = null,
    val platform: String? = null,
    val arrivalPlatform: String? = null,
    val tripId: String? = null,
    val source: String? = null,
    val serviceDate: String? = null,
)

data class Journey(
    val id: String,
    val line: String,
    val destination: String,
    val mode: VehicleMode,
    val calls: List<Call>,
    val platform: String? = null,
    val status: String = "Scheduled",
    val departure: String? = null,
    val expected: String? = null,
    val serviceDate: String? = null,
    val source: String? = null,
    val arrival: String? = null,
    val durationMinutes: Int? = null,
    val legs: List<JourneyLeg> = emptyList(),
    val occupancy: String? = null,
    val fare: Double? = null,
    val isPeak: Boolean? = null,
    val path: List<Pair<Double, Double>> = emptyList(),
    val destinationStopId: String? = null,
)

data class SavedCommute(
    val id: String,
    val label: String,
    val origin: Stop,
    val destination: Stop,
)

data class Vehicle(
    val id: String,
    val tripId: String,
    val mode: VehicleMode,
    val lat: Double,
    val lon: Double,
    val observedAt: Long?,
    val stopId: String? = null,
    val stopSequence: Int? = null,
    val currentStatus: String? = null,
    val serviceDate: String? = null,
    val source: String? = null,
    val occupancy: String? = null,
    val route: String? = null,
    val label: String? = null,
    val locationLabel: String? = null,
)

data class ServiceAlert(
    val id: String,
    val title: String,
    val body: String,
    val severity: String,
    val lines: List<String>,
    val updated: String? = null,
)

data class Timetable(
    val station: Stop,
    val date: String,
    val journeys: List<Journey>,
    val savedAt: Long? = null,
    val completeness: String? = null,
    val requestedStationId: String? = null,
    val requestedTime: String? = null,
    val nextTime: String? = null,
)

data class VehicleSnapshot(
    val vehicles: List<Vehicle>,
    val fetchedAt: Long? = null,
    val unavailableFeeds: List<String> = emptyList(),
    val isStaleCache: Boolean = false,
    val cacheError: String? = null,
)

data class CachedDepartures(
    val journeys: List<Journey>,
    val fetchedAt: Long,
)

data class SignalPreferences(val theme: String = "Light", val timeFormat: String = "24-hour", val notifications: Boolean = false)

sealed class SignalException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    val userMessage: String
        get() {
            val msg = message?.trim().orEmpty()
            val rootCause = cause
            return when {
                this is Http && statusCode in 500..599 ->
                    "Live transport data is temporarily unavailable. Please try again in a moment."
                rootCause is SocketTimeoutException ||
                    msg.contains("SocketTimeoutException", ignoreCase = true) ||
                    msg.contains("timed out", ignoreCase = true) ||
                    msg.contains("timeout", ignoreCase = true) ->
                    "The server took too long to respond. Tap Retry to try again."
                rootCause is ConnectException ||
                    rootCause is UnknownHostException ||
                    msg.contains("ConnectException", ignoreCase = true) ||
                    msg.contains("UnknownHostException", ignoreCase = true) ||
                    msg.contains("Could not connect to the Next Signal server", ignoreCase = true) ||
                    msg.contains("Failed to connect", ignoreCase = true) ||
                    msg.contains("Unable to resolve host", ignoreCase = true) ->
                    "Can't reach Next Signal right now. Check your internet connection and try again."
                msg.isNotBlank() -> msg
                else -> "Could not load current transport data"
            }
        }

    class Http(val statusCode: Int, message: String) : SignalException(message)
    class Connection(message: String, cause: Throwable? = null) : SignalException(message, cause)
    class InvalidResponse(message: String, cause: Throwable? = null) : SignalException(message, cause)
}

fun journeyFavoriteKey(journey: Journey): String {
    val legSignature = journey.legs
        .filter { !it.mode.equals("walk", ignoreCase = true) }
        .joinToString(">") { "${it.mode}:${it.line}:${it.from.orEmpty()}-${it.to.orEmpty()}" }
    val baseId = journey.id.ifBlank { "${journey.line}|${journey.destination}" }
    return listOf(
        baseId,
        journey.departure.orEmpty(),
        journey.arrival.orEmpty(),
        legSignature,
    ).joinToString("|")
}

internal fun dedupeCommutes(commutes: List<SavedCommute>): List<SavedCommute> {
    val seenIds = HashSet<String>()
    val seenPairs = HashSet<Pair<String, String>>()
    return buildList {
        for (commute in commutes) {
            val pair = commute.origin.id to commute.destination.id
            if (seenIds.add(commute.id) && seenPairs.add(pair)) {
                add(commute)
            }
        }
    }
}

internal fun resolveOnboarded(
    hasOnboardedKey: Boolean,
    storedValue: Boolean,
    hasExistingUserData: Boolean,
): Boolean = when {
    hasOnboardedKey -> storedValue
    hasExistingUserData -> true
    else -> false
}

internal fun legacyCacheKeysToRemove(keys: Set<String>): List<String> =
    keys.filter { it.startsWith("departures:") || it.startsWith("last_vehicle_snapshot:") }

internal fun filterUpcomingDepartures(
    journeys: List<Journey>,
    nowMs: Long = System.currentTimeMillis(),
): List<Journey> = journeys.filter { journey ->
    val epoch = departureEpoch(journey.expected ?: journey.departure)
    epoch == null || epoch >= nowMs - 60_000L
}

internal class DeparturesFileCache(
    private val dir: File,
    private val maxStations: Int = SignalRepository.MAX_CACHED_DEPARTURE_STATIONS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastTouchedMs = 0L

    @Synchronized
    private fun nextTouchTime(now: Long): Long {
        lastTouchedMs = maxOf(now, lastTouchedMs + 1L)
        return lastTouchedMs
    }

    @Synchronized
    fun put(station: String, journeys: List<Journey>, fetchedAt: Long = clock()) {
        if (station.isBlank()) return
        if (!dir.exists()) dir.mkdirs()
        val file = stationFile(station)
        val payload = JSONObject()
            .put("station", station.trim())
            .put("fetchedAt", fetchedAt)
            .put("journeys", encodeArray(journeys.map(::encodeJourneyJson)))
            .toString()
        file.writeText(payload, StandardCharsets.UTF_8)
        file.setLastModified(nextTouchTime(clock()))
        evictIfNeeded()
    }

    @Synchronized
    fun get(
        station: String,
        maxAgeMs: Long = SignalRepository.DEFAULT_DEPARTURES_CACHE_MAX_AGE_MS,
        nowMs: Long = clock(),
    ): CachedDepartures? {
        if (station.isBlank()) return null
        val file = stationFile(station)
        if (!file.exists()) return null
        val parsed = try {
            JSONObject(file.readText(StandardCharsets.UTF_8))
        } catch (_: Exception) {
            runCatching { file.delete() }
            return null
        }
        val fetchedAt = parsed.optLongOrNull("fetchedAt") ?: run {
            runCatching { file.delete() }
            return null
        }
        if (nowMs - fetchedAt > maxAgeMs || fetchedAt > nowMs + 60_000L) {
            runCatching { file.delete() }
            return null
        }
        file.setLastModified(nextTouchTime(nowMs))
        val journeys = (parsed.optJSONArray("journeys") ?: JSONArray())
            .objects()
            .mapNotNull(::parseJourneyJson)
        return CachedDepartures(journeys = journeys, fetchedAt = fetchedAt)
    }

    @Synchronized
    fun fileCount(): Int = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") }?.size ?: 0

    private fun evictIfNeeded() {
        val files = dir.listFiles { file -> file.isFile && file.name.endsWith(".json") } ?: return
        if (files.size <= maxStations) return
        val sorted = files.sortedWith(compareBy<File> { it.lastModified() }.thenBy { it.name })
        val toDelete = files.size - maxStations
        for (i in 0 until toDelete) {
            runCatching { sorted[i].delete() }
        }
    }

    private fun stationFile(station: String): File {
        val normalized = station.trim().lowercase()
        val safePrefix = normalized.replace(Regex("[^a-z0-9_-]"), "_").take(40).ifBlank { "stop" }
        val hash = Integer.toHexString(normalized.hashCode())
        return File(dir, "${safePrefix}_${hash}.json")
    }
}

internal class BoundedVehicleCache(
    private val maxEntries: Int = SignalRepository.MAX_VEHICLE_CACHE_ENTRIES,
    private val maxStaleAgeMs: Long = SignalRepository.MAX_VEHICLE_CACHE_AGE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(
        val mode: VehicleMode?,
        val tripId: String?,
        val minLat: Double?,
        val maxLat: Double?,
        val minLon: Double?,
        val maxLon: Double?,
        val snapshot: VehicleSnapshot,
        val cachedAtMs: Long,
    )

    private val entries = object : LinkedHashMap<String, Entry>(maxEntries, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?): Boolean =
            size > maxEntries
    }

    @Synchronized
    fun put(
        mode: VehicleMode?,
        tripId: String?,
        minLat: Double?,
        maxLat: Double?,
        minLon: Double?,
        maxLon: Double?,
        snapshot: VehicleSnapshot,
    ) {
        val key = cacheKey(mode, tripId, minLat, maxLat, minLon, maxLon)
        entries[key] = Entry(
            mode = mode,
            tripId = tripId,
            minLat = minLat,
            maxLat = maxLat,
            minLon = minLon,
            maxLon = maxLon,
            snapshot = snapshot,
            cachedAtMs = clock(),
        )
    }

    @Synchronized
    fun get(
        mode: VehicleMode?,
        tripId: String?,
        minLat: Double?,
        maxLat: Double?,
        minLon: Double?,
        maxLon: Double?,
    ): VehicleSnapshot? {
        val now = clock()
        val exactKey = cacheKey(mode, tripId, minLat, maxLat, minLon, maxLon)
        val candidateEntry = entries[exactKey] ?: run {
            if (tripId == null && minLat != null && maxLat != null && minLon != null && maxLon != null) {
                entries.entries.reversed().firstOrNull { (_, entry) ->
                    entry.mode == mode &&
                        entry.tripId == null &&
                        bboxOverlaps(entry, minLat, maxLat, minLon, maxLon) &&
                        !isExpired(entry, now)
                }?.value
            } else null
        } ?: return null

        if (isExpired(candidateEntry, now)) {
            entries.remove(exactKey)
            return null
        }
        if (tripId == null && minLat != null && maxLat != null && minLon != null && maxLon != null) {
            if (!bboxOverlaps(candidateEntry, minLat, maxLat, minLon, maxLon)) {
                return null
            }
        }
        return candidateEntry.snapshot
    }

    @Synchronized
    fun size(): Int = entries.size

    private fun isExpired(entry: Entry, now: Long): Boolean {
        val refTime = entry.snapshot.fetchedAt ?: entry.cachedAtMs
        return now - refTime > maxStaleAgeMs
    }

    private fun bboxOverlaps(
        entry: Entry,
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
    ): Boolean {
        val eMinLat = entry.minLat ?: return true
        val eMaxLat = entry.maxLat ?: return true
        val eMinLon = entry.minLon ?: return true
        val eMaxLon = entry.maxLon ?: return true
        return eMaxLat >= minLat && eMinLat <= maxLat && eMaxLon >= minLon && eMinLon <= maxLon
    }

    private fun cacheKey(
        mode: VehicleMode?,
        tripId: String?,
        minLat: Double?,
        maxLat: Double?,
        minLon: Double?,
        maxLon: Double?,
    ): String {
        val modePart = mode?.name.orEmpty()
        val tripPart = tripId.orEmpty()
        if (tripId == null && minLat != null && maxLat != null && minLon != null && maxLon != null) {
            val qMinLat = (minLat * 20.0).roundToInt()
            val qMaxLat = (maxLat * 20.0).roundToInt()
            val qMinLon = (minLon * 20.0).roundToInt()
            val qMaxLon = (maxLon * 20.0).roundToInt()
            return "$modePart:$tripPart:$qMinLat:$qMaxLat:$qMinLon:$qMaxLon"
        }
        return "$modePart:$tripPart:all"
    }
}

/** One client for the Next Signal backend and durable, on-device rider data. */
class SignalRepository(
    context: Context,
    baseUrl: String = BuildConfig.SIGNAL_API_BASE,
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val rootUrl = baseUrl.trim().trimEnd('/')
    private val departuresCache = DeparturesFileCache(File(appContext.cacheDir, "departures_cache"))
    private val vehicleCache = BoundedVehicleCache()
    val isDemo: Boolean get() = rootUrl.isBlank()

    init {
        require(rootUrl.isEmpty() || isAllowedBaseUrl(rootUrl, BuildConfig.DEBUG)) {
            "SignalRepository requires an HTTPS base URL (or debug localhost)."
        }
        cleanupLegacyCachePrefs()
    }

    private fun cleanupLegacyCachePrefs() {
        if (prefs.getBoolean(KEY_LEGACY_CACHE_CLEANED, false)) return
        val toRemove = legacyCacheKeysToRemove(prefs.all.keys)
        prefs.edit {
            toRemove.forEach(::remove)
            putBoolean(KEY_LEGACY_CACHE_CLEANED, true)
        }
    }

    fun lastStation(): Stop? = prefs.getString("last_station", null)?.let {
        runCatching { parseStop(JSONObject(it)) }.getOrNull()
    }

    fun rememberStation(stop: Stop) {
        prefs.edit { putString("last_station", encodeStop(stop).toString()) }
    }

    fun homeStation(): Stop? = prefs.getString(KEY_HOME_STATION, null)?.let {
        runCatching { parseStop(JSONObject(it)) }.getOrNull()
    }

    fun rememberHomeStation(stop: Stop) {
        prefs.edit { putString(KEY_HOME_STATION, encodeStop(stop).toString()) }
    }

    fun workStation(): Stop? = prefs.getString(KEY_WORK_STATION, null)?.let {
        runCatching { parseStop(JSONObject(it)) }.getOrNull()
    }

    fun rememberWorkStation(stop: Stop) {
        prefs.edit { putString(KEY_WORK_STATION, encodeStop(stop).toString()) }
    }

    fun savedCommutes(): List<SavedCommute> =
        dedupeCommutes(parseArray(prefs.getString(KEY_SAVED_COMMUTES, null)) { parseCommute(it) })

    fun saveCommute(commute: SavedCommute) {
        val existing = savedCommutes().filterNot {
            it.id == commute.id ||
                (it.origin.id == commute.origin.id && it.destination.id == commute.destination.id)
        }
        val updated = (listOf(commute) + existing).take(MAX_SAVED_COMMUTES)
        prefs.edit { putString(KEY_SAVED_COMMUTES, encodeArray(updated.map(::encodeCommute)).toString()) }
    }

    fun removeCommute(id: String) {
        val updated = savedCommutes().filterNot { it.id == id }
        prefs.edit { putString(KEY_SAVED_COMMUTES, encodeArray(updated.map(::encodeCommute)).toString()) }
    }

    fun isOnboarded(): Boolean {
        val hasKey = prefs.contains(KEY_ONBOARDED)
        val storedValue = if (hasKey) prefs.getBoolean(KEY_ONBOARDED, false) else false
        val hasExistingUserData = listOf(
            "last_station",
            KEY_HOME_STATION,
            KEY_SAVED_COMMUTES,
            KEY_FAVORITES,
            KEY_TIMETABLES,
        ).any { prefs.contains(it) }
        val resolved = resolveOnboarded(hasKey, storedValue, hasExistingUserData)
        if (!hasKey && resolved) {
            prefs.edit { putBoolean(KEY_ONBOARDED, true) }
        }
        return resolved
    }

    fun setOnboarded(value: Boolean) {
        prefs.edit { putBoolean(KEY_ONBOARDED, value) }
    }

    suspend fun nearbyStops(lat: Double, lon: Double): List<Stop> {
        if (isDemo) return emptyList()
        val response = getJson("/api/mobile/nearby", mapOf("lat" to lat.toString(), "lon" to lon.toString()))
        return withContext(Dispatchers.Default) {
            (response.optJSONArray("stops") ?: JSONArray()).objects().mapNotNull(::parseStop)
        }
    }

    suspend fun stops(query: String): List<Stop> {
        if (isDemo) return SignalDemo.stops(query)
        val response = getJson("/api/stop-finder", mapOf("query" to query))
        return withContext(Dispatchers.Default) {
            (response.optJSONArray("locations") ?: JSONArray()).objects()
                .mapNotNull(::parseStop)
                .filterNot { isNonStopId(it.id) }
        }
    }

    suspend fun alerts(): List<ServiceAlert> {
        if (isDemo) return emptyList()
        val response = getJson("/api/mobile/alerts")
        return withContext(Dispatchers.Default) {
            (response.optJSONArray("alerts") ?: response.optJSONArray("items") ?: JSONArray())
                .objects()
                .mapIndexedNotNull(::parseAlert)
        }
    }

    suspend fun departures(
        station: String,
        mode: VehicleMode? = null,
        limit: Int? = null,
    ): List<Journey> {
        if (isDemo) return SignalDemo.departures(station)
        val params = buildMap {
            put("station", station)
            mode?.let { put("mode", modeToApiParam(it)) }
            limit?.let { put("limit", it.coerceIn(1, 150).toString()) }
        }
        val response = getJson("/api/mobile/departures", params)
        return withContext(Dispatchers.Default) {
            val loaded = parseJourneys(response)
            if (mode == null) {
                departuresCache.put(station, loaded)
            }
            loaded
        }
    }

    fun cachedDeparturesWithMeta(
        station: String,
        maxAgeMs: Long = DEFAULT_DEPARTURES_CACHE_MAX_AGE_MS,
    ): CachedDepartures? {
        if (isDemo) return CachedDepartures(SignalDemo.departures(station), System.currentTimeMillis())
        return departuresCache.get(station, maxAgeMs)
    }

    /** Last successful result for instant station reopen while the live request refreshes. */
    fun cachedDepartures(station: String): List<Journey> {
        val cached = cachedDeparturesWithMeta(station) ?: return emptyList()
        if (isDemo) return cached.journeys
        return filterUpcomingDepartures(cached.journeys)
    }

    suspend fun journeys(
        from: String,
        to: String,
        date: String? = null,
        time: String? = null,
        arriveBy: Boolean = false,
        mode: VehicleMode? = null,
    ): List<Journey> {
        if (isDemo) return SignalDemo.journeys(from, to)
        val params = buildMap {
            put("from", from)
            put("to", to)
            date?.let { put("date", it) }
            time?.let { put("time", it) }
            put("arriveBy", arriveBy.toString())
            mode?.let { put("mode", modeToApiParam(it)) }
        }
        val response = getJson("/api/mobile/journeys", params)
        return withContext(Dispatchers.Default) {
            parseJourneys(response)
        }
    }

    suspend fun vehicles(
        tripId: String? = null,
        mode: VehicleMode? = null,
        minLat: Double? = null,
        maxLat: Double? = null,
        minLon: Double? = null,
        maxLon: Double? = null,
        limit: Int? = null,
    ): VehicleSnapshot {
        if (isDemo) return SignalDemo.vehicles()
        val hasValidBbox = tripId == null &&
            minLat != null && maxLat != null && minLon != null && maxLon != null &&
            minLat.isFinite() && maxLat.isFinite() && minLon.isFinite() && maxLon.isFinite() &&
            minLat < maxLat && minLon < maxLon
        val params = buildMap {
            tripId?.let { put("tripId", it) }
            mode?.let { put("mode", modeToApiParam(it)) }
            if (hasValidBbox) {
                put("minLat", minLat.toString())
                put("maxLat", maxLat.toString())
                put("minLon", minLon.toString())
                put("maxLon", maxLon.toString())
                put("limit", (limit ?: DEFAULT_VEHICLE_LIMIT).coerceIn(1, MAX_VEHICLE_LIMIT).toString())
            } else if (limit != null && tripId == null) {
                put("limit", limit.coerceIn(1, MAX_VEHICLE_LIMIT).toString())
            }
        }
        return try {
            val response = getJson("/api/mobile/vehicles", params)
            val snapshot = withContext(Dispatchers.Default) {
                parseVehicleSnapshotJson(response)
            }
            vehicleCache.put(
                mode = mode,
                tripId = tripId,
                minLat = if (hasValidBbox) minLat else null,
                maxLat = if (hasValidBbox) maxLat else null,
                minLon = if (hasValidBbox) minLon else null,
                maxLon = if (hasValidBbox) maxLon else null,
                snapshot = snapshot,
            )
            snapshot
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SignalException) {
            currentCoroutineContext().ensureActive()
            val cached = vehicleCache.get(
                mode = mode,
                tripId = tripId,
                minLat = if (hasValidBbox) minLat else null,
                maxLat = if (hasValidBbox) maxLat else null,
                minLon = if (hasValidBbox) minLon else null,
                maxLon = if (hasValidBbox) maxLon else null,
            ) ?: throw error
            cached.copy(isStaleCache = true, cacheError = error.userMessage)
        }
    }

    suspend fun timetable(station: String, date: String, time: String? = null): Timetable {
        if (isDemo) return SignalDemo.timetable(station, date)
        val params = buildMap {
            put("station", station)
            put("date", date)
            if (!time.isNullOrBlank()) put("time", time)
        }
        val response = getJson("/api/mobile/timetable", params)
        return withContext(Dispatchers.Default) {
            val parsed = parseTimetable(response)
            parsed.copy(
                requestedStationId = parsed.requestedStationId ?: station,
                requestedTime = parsed.requestedTime ?: time,
            )
        }
    }

    fun savedTimetables(): List<Timetable> = parseArray(prefs.getString(KEY_TIMETABLES, null)) { parseTimetable(it) }

    fun saveTimetable(timetable: Timetable) {
        val effectiveStationId = timetable.requestedStationId?.takeIf { it.isNotBlank() } ?: timetable.station.id
        val normalized = timetable.copy(
            savedAt = System.currentTimeMillis(),
            requestedStationId = effectiveStationId,
        )
        val key = timetableKey(effectiveStationId, normalized.date)
        val updated = savedTimetables().filterNot {
            val existingId = it.requestedStationId?.takeIf { s -> s.isNotBlank() } ?: it.station.id
            timetableKey(existingId, it.date) == key
        } + normalized
        prefs.edit { putString(KEY_TIMETABLES, encodeArray(updated.map(::encodeTimetable)).toString()) }
    }

    fun removeTimetable(stationId: String, date: String) {
        val key = timetableKey(stationId, date)
        val updated = savedTimetables().filterNot {
            val existingId = it.requestedStationId?.takeIf { s -> s.isNotBlank() } ?: it.station.id
            timetableKey(existingId, it.date) == key
        }
        prefs.edit { putString(KEY_TIMETABLES, encodeArray(updated.map(::encodeTimetable)).toString()) }
    }

    fun preferences(): SignalPreferences {
        val json = try { JSONObject(prefs.getString(KEY_PREFERENCES, "{}").orEmpty()) } catch (_: JSONException) { JSONObject() }
        return SignalPreferences(
            theme = json.optString("theme", "Light"),
            timeFormat = json.optString("timeFormat", "24-hour"),
            notifications = json.optBoolean("notifications", false),
        )
    }

    fun savePreferences(prefs: SignalPreferences) {
        val json = JSONObject().put("theme", prefs.theme).put("timeFormat", prefs.timeFormat).put("notifications", prefs.notifications)
        this.prefs.edit { putString(KEY_PREFERENCES, json.toString()) }
    }

    fun favorites(): List<Journey> = parseArray(prefs.getString(KEY_FAVORITES, null)) { parseJourney(it) }

    fun toggleFavorite(journey: Journey) {
        val key = journeyFavoriteKey(journey)
        val existing = favorites()
        val updated = if (existing.any { journeyFavoriteKey(it) == key }) {
            existing.filterNot { journeyFavoriteKey(it) == key }
        } else {
            existing + journey
        }
        prefs.edit { putString(KEY_FAVORITES, encodeArray(updated.map(::encodeJourney)).toString()) }
    }

    private suspend fun getJson(path: String, params: Map<String, String> = emptyMap()): JSONObject =
        fetchJson(rootUrl, path, params, BuildConfig.DEBUG, READ_TIMEOUT_MS)

    private fun parseJourneys(json: JSONObject): List<Journey> = parseJourneysJson(json)

    private fun parseJourney(json: JSONObject): Journey? = parseJourneyJson(json)

    private fun parseAlert(index: Int, json: JSONObject): ServiceAlert? {
        val title = json.optNullableString("title")
            ?: json.optNullableString("header")
            ?: json.optNullableString("subtitle")
            ?: return null
        val body = json.optNullableString("body")
            ?: json.optNullableString("description")
            ?: json.optNullableString("content")
            ?: json.optNullableString("subtitle")
            ?: ""
        val severity = (json.optNullableString("severity")
            ?: json.optNullableString("priority")
            ?: "info").lowercase()
        val linesArray = json.optJSONArray("lines")
        val lines = if (linesArray != null) {
            (0 until linesArray.length())
                .mapNotNull { i -> linesArray.optString(i).takeIf(String::isNotBlank) }
                .distinct()
        } else {
            listOfNotNull(json.optNullableString("line"))
        }
        return ServiceAlert(
            id = json.optNullableString("id") ?: "alert-$index",
            title = title,
            body = body,
            severity = severity,
            lines = lines,
            updated = json.optNullableString("updated") ?: json.optNullableString("updatedAt"),
        )
    }

    private fun parseStop(json: JSONObject): Stop? = parseStopJson(json)

    private fun parseVehicle(json: JSONObject): Vehicle? = parseVehicleJson(json)

    private fun parseTimetable(json: JSONObject): Timetable = parseTimetableJson(json)

    private fun encodeTimetable(value: Timetable): JSONObject = encodeTimetableJson(value)

    private fun encodeJourney(value: Journey): JSONObject = encodeJourneyJson(value)

    private fun encodeStop(value: Stop): JSONObject = encodeStopJson(value)

    private fun parseCommute(json: JSONObject): SavedCommute? {
        val id = json.optNullableString("id") ?: return null
        val origin = json.optJSONObject("origin")?.let(::parseStop) ?: return null
        val destination = json.optJSONObject("destination")?.let(::parseStop) ?: return null
        val label = json.optNullableString("label") ?: "${origin.name} to ${destination.name}"
        return SavedCommute(id = id, label = label, origin = origin, destination = destination)
    }

    private fun encodeCommute(value: SavedCommute) = JSONObject()
        .put("id", value.id)
        .put("label", value.label)
        .put("origin", encodeStop(value.origin))
        .put("destination", encodeStop(value.destination))

    private fun <T> parseArray(raw: String?, parser: (JSONObject) -> T?): List<T> = try {
        JSONArray(raw ?: "[]").objects().mapNotNull(parser)
    } catch (_: JSONException) { emptyList() }

    private fun timetableKey(stationId: String, date: String) = "$stationId|$date"

    private fun modeToApiParam(mode: VehicleMode): String = when (mode) {
        VehicleMode.TRAIN -> "train"
        VehicleMode.METRO -> "metro"
        VehicleMode.LIGHT_RAIL -> "lightRail"
        VehicleMode.BUS -> "bus"
        VehicleMode.FERRY -> "ferry"
    }

    internal companion object {
        const val PREFS = "next_signal_local_data"
        const val KEY_TIMETABLES = "saved_timetables"
        const val KEY_FAVORITES = "favorite_journeys"
        const val KEY_PREFERENCES = "rider_preferences"
        const val KEY_ONBOARDED = "onboarding_complete"
        const val KEY_SAVED_COMMUTES = "saved_commutes"
        const val KEY_HOME_STATION = "home_station"
        const val KEY_WORK_STATION = "work_station"
        const val KEY_LEGACY_CACHE_CLEANED = "legacy_cache_cleaned_v1"
        const val MAX_SAVED_COMMUTES = 8
        const val MAX_CACHED_DEPARTURE_STATIONS = 15
        const val DEFAULT_DEPARTURES_CACHE_MAX_AGE_MS = 30 * 60_000L
        const val MAX_VEHICLE_CACHE_ENTRIES = 8
        const val MAX_VEHICLE_CACHE_AGE_MS = 5 * 60_000L
        const val DEFAULT_VEHICLE_LIMIT = 120
        const val MAX_VEHICLE_LIMIT = 200
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 15_000
    }
}

internal suspend fun fetchJson(
    rootUrl: String,
    path: String,
    params: Map<String, String> = emptyMap(),
    isDebug: Boolean = BuildConfig.DEBUG,
    readTimeoutMs: Int = SignalRepository.READ_TIMEOUT_MS,
): JSONObject {
    if (!isAllowedBaseUrl(rootUrl, isDebug)) {
        throw SignalException.Connection("Insecure server URL rejected")
    }
    val query = params.entries.joinToString("&") { (key, value) -> "${key.urlEncoded()}=${value.urlEncoded()}" }
    val pathWithQuery = if (query.isEmpty()) path else "$path?$query"
    val url = URL(rootUrl + pathWithQuery)
    if (!isAllowedUrl(url, isDebug)) {
        throw SignalException.Connection("Insecure request protocol rejected")
    }
    val body = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        suspendCancellableCoroutine<String> { continuation ->
            val startNs = System.nanoTime()
            val connection = try {
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = SignalRepository.CONNECT_TIMEOUT_MS
                    readTimeout = readTimeoutMs
                    setRequestProperty("Accept", "application/json")
                    useCaches = false
                }
            } catch (error: Exception) {
                logHttpDebug("GET", pathWithQuery, null, startNs, isDebug)
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        SignalException.Connection("Could not connect to the Next Signal server", error),
                    )
                }
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation {
                runCatching { connection.disconnect() }
            }
            try {
                if (!continuation.isActive) {
                    runCatching { connection.disconnect() }
                    return@suspendCancellableCoroutine
                }
                val status = connection.responseCode
                logHttpDebug("GET", pathWithQuery, status, startNs, isDebug)
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (!continuation.isActive) return@suspendCancellableCoroutine
                if (status !in 200..299) {
                    continuation.resumeWithException(SignalException.Http(status, "Next Signal returned HTTP $status"))
                } else {
                    continuation.resume(text)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: SignalException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            } catch (error: Exception) {
                logHttpDebug("GET", pathWithQuery, null, startNs, isDebug)
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        SignalException.Connection("Could not load current transport data", error),
                    )
                }
            } finally {
                runCatching { connection.disconnect() }
            }
        }
    }
    return withContext(Dispatchers.Default) {
        currentCoroutineContext().ensureActive()
        try {
            JSONObject(body)
        } catch (error: JSONException) {
            throw SignalException.InvalidResponse("Next Signal returned invalid JSON", error)
        }
    }
}

private fun logHttpDebug(method: String, pathWithQuery: String, status: Int?, startNs: Long, isDebug: Boolean) {
    if (!isDebug) return
    val durationMs = (System.nanoTime() - startNs) / 1_000_000L
    val statusText = status?.toString() ?: "ERR"
    runCatching { Log.d("SignalHttp", "$method $pathWithQuery -> $statusText (${durationMs}ms)") }
}

internal fun parseJourneysJson(json: JSONObject): List<Journey> =
    (json.optJSONArray("journeys") ?: JSONArray()).objects().mapNotNull(::parseJourneyJson)

internal fun parseJourneyJson(json: JSONObject): Journey? {
    val legs = json.optJSONArray("legs")
    if (legs != null && legs.objects().any { it.has("transportation") } && !json.has("line")) {
        return parseLegacyJourneyJson(json, legs)
    }
    val line = json.optString("line").ifBlank { json.optString("route") }
    val destination = json.optString("destination")
    val calls = (json.optJSONArray("calls") ?: json.optJSONArray("stops") ?: JSONArray())
        .objects().mapNotNull(::parseCallJson)
    if (line.isBlank() && destination.isBlank() && calls.isEmpty()) return null
    val mode = parseVehicleMode(json.optString("mode"), line)
    val rawPlatform = json.optNullableString("platform")?.let(::sanitizeRiderText)?.takeIf { it.isNotBlank() }
    return Journey(
        id = json.optString("id", "${line}|${json.optString("departure")}|${destination}"),
        line = line,
        destination = destination,
        mode = mode,
        calls = calls,
        platform = rawPlatform,
        status = json.optString("status", "Scheduled"),
        departure = json.optNullableString("departure"),
        expected = json.optNullableString("expected"),
        serviceDate = json.optNullableString("serviceDate"),
        source = json.optNullableString("source"),
        arrival = json.optNullableString("arrival"),
        durationMinutes = json.optInt("durationMinutes", -1).takeIf { it >= 0 },
        legs = (json.optJSONArray("legs") ?: JSONArray()).objects().map {
            JourneyLeg(
                mode = it.optString("mode"),
                line = it.optString("line"),
                from = it.optNullableString("from"),
                to = it.optNullableString("to"),
                departure = it.optNullableString("departure"),
                arrival = it.optNullableString("arrival"),
                platform = it.optNullableString("platform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
                arrivalPlatform = it.optNullableString("arrivalPlatform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
                tripId = it.optNullableString("tripId"),
                source = it.optNullableString("source"),
                serviceDate = it.optNullableString("serviceDate"),
            )
        },
        occupancy = json.optNullableString("occupancy"),
        fare = json.optDoubleOrNull("fare"),
        isPeak = json.optBooleanOrNull("isPeak"),
        path = (json.optJSONArray("path") ?: JSONArray()).let { arr ->
            buildList {
                for (i in 0 until arr.length()) {
                    val pt = arr.optJSONArray(i) ?: continue
                    if (pt.length() < 2) continue
                    val lat = pt.optDouble(0, Double.NaN)
                    val lon = pt.optDouble(1, Double.NaN)
                    if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                        add(lat to lon)
                    }
                }
            }
        },
        destinationStopId = json.optNullableString("destinationStopId"),
    )
}

private fun parseLegacyJourneyJson(journey: JSONObject, legs: JSONArray): Journey? {
    val calls = mutableListOf<Call>()
    var line = ""
    var destination = ""
    var platform: String? = null
    var status = "Scheduled"
    var departure: String? = null
    var expected: String? = null
    var mode = VehicleMode.TRAIN
    for (leg in legs.objects()) {
        val origin = leg.optJSONObject("origin") ?: continue
        val end = leg.optJSONObject("destination") ?: continue
        val transportation = leg.optJSONObject("transportation") ?: JSONObject()
        val serviceName = transportation.optString("name").ifBlank { transportation.optString("number") }
        val legMode = transportation.optJSONObject("product")?.optIntOrNull("class")?.let(::parseTfnswProductClass)
            ?: VehicleMode.TRAIN
        if (transportation.optJSONObject("product") != null) {
            line = serviceName.ifBlank { line }
            mode = legMode
            destination = end.optString("name").substringBefore(",").ifBlank { destination }
            departure = origin.optString("departureTimeEstimated").ifBlank { origin.optString("departureTimePlanned") }.ifBlank { departure }
            expected = departure
            val props = transportation.optJSONObject("properties") ?: JSONObject()
            platform = (props.optNullableString("platformName") ?: props.optNullableString("plannedPlatformName"))
                ?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank)
            if (leg.optJSONArray("realtimeStatus") != null) status = "Live"
            if (leg.optInt("occupancyStatus", 0) > 0) status += " · Capacity reported"
        }
        if (calls.isEmpty()) {
            val origStop = parseStopJson(origin) ?: continue
            calls += Call(
                stop = origStop,
                time = origin.optString("departureTimeEstimated").ifBlank { origin.optString("departureTimePlanned") }.ifBlank { null },
                line = serviceName.ifBlank { null },
                mode = legMode,
            )
        }
        val sequence = leg.optJSONArray("stopSequence")
        sequence?.objects()?.forEach { stopJson ->
            if (stopJson.optBoolean("passing", false)) return@forEach
            val stop = parseStopJson(stopJson) ?: return@forEach
            val time = stopJson.optString("arrivalTimeEstimated")
                .ifBlank { stopJson.optString("arrivalTimePlanned") }
                .ifBlank { stopJson.optString("departureTimeEstimated") }
                .ifBlank { stopJson.optString("departureTimePlanned") }
                .ifBlank { null }
            if (time == null) return@forEach
            if (calls.lastOrNull()?.stop?.id != stop.id) {
                calls += Call(stop = stop, time = time, line = serviceName.ifBlank { null }, mode = legMode)
            }
        }
        val destinationStop = parseStopJson(end)
        if (destinationStop != null && calls.lastOrNull()?.stop?.id != destinationStop.id) {
            calls += Call(
                stop = destinationStop,
                time = end.optString("arrivalTimeEstimated").ifBlank { end.optString("arrivalTimePlanned") }.ifBlank { null },
                line = serviceName.ifBlank { null },
                mode = legMode,
            )
        }
    }
    if (line.isBlank()) line = "Journey"
    return Journey(
        id = journey.optString("id", "${line}|${departure}|${destination}"),
        line = line,
        destination = destination,
        mode = mode,
        calls = calls,
        platform = platform,
        status = status,
        departure = departure,
        expected = expected,
    )
}

internal fun parseCallJson(json: JSONObject): Call? {
    if (json.optBoolean("passing", false)) return null
    val stop = json.optJSONObject("stop")?.let(::parseStopJson) ?: parseStopJson(json) ?: return null
    val callLine = json.optNullableString("line")
    val rawMode = json.optNullableString("mode")
    val callMode = when {
        rawMode != null -> parseModeStringOrNull(rawMode)
        callLine != null -> parseVehicleModeOrNull(callLine)
        else -> stop.mode
    }
    return Call(
        stop = stop,
        time = json.optNullableString("time") ?: json.optNullableString("arrival") ?: json.optNullableString("departure"),
        line = callLine,
        platform = json.optNullableString("platform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
        arrivalPlatform = json.optNullableString("arrivalPlatform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
        departurePlatform = json.optNullableString("departurePlatform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
        isTransfer = json.optBoolean("isTransfer", false),
        transferToLine = json.optNullableString("transferToLine"),
        mode = callMode,
    )
}

internal fun parseVehicleJson(json: JSONObject): Vehicle? {
    val lat = json.optDoubleOrNull("lat") ?: json.optDoubleOrNull("latitude") ?: return null
    val lon = json.optDoubleOrNull("lon") ?: json.optDoubleOrNull("longitude") ?: return null
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    val route = json.optNullableString("route")
    val mode = parseVehicleMode(json.optString("mode"), json.optString("line").ifBlank { route.orEmpty() })
    val rawLocationLabel = json.optNullableString("locationLabel")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank)
    return Vehicle(
        id = json.optString("id").ifBlank { json.optString("vehicleId", "vehicle") },
        tripId = json.optString("tripId").ifBlank { json.optString("id") },
        mode = mode,
        lat = lat,
        lon = lon,
        observedAt = json.optLongOrNull("observedAt"),
        stopId = json.optNullableString("stopId"),
        stopSequence = json.optIntOrNull("stopSequence"),
        currentStatus = json.optNullableString("currentStatus"),
        serviceDate = json.optNullableString("serviceDate"),
        source = json.optNullableString("source"),
        occupancy = json.optNullableString("occupancy"),
        route = route,
        label = json.optNullableString("label"),
        locationLabel = rawLocationLabel,
    )
}

internal fun parseVehicleSnapshotJson(json: JSONObject): VehicleSnapshot {
    val fetchedAt = json.optLongOrNull("fetchedAt")
    val unavailableFeeds = (json.optJSONArray("unavailableFeeds") ?: JSONArray()).let { arr ->
        buildList {
            for (i in 0 until arr.length()) {
                val feed = arr.optString(i).trim()
                if (feed.isNotBlank()) add(feed)
            }
        }.distinct()
    }
    return VehicleSnapshot(
        vehicles = (json.optJSONArray("vehicles") ?: JSONArray()).objects().mapNotNull(::parseVehicleJson),
        fetchedAt = fetchedAt,
        unavailableFeeds = unavailableFeeds,
        isStaleCache = false,
        cacheError = null,
    )
}

internal fun parseTimetableJson(json: JSONObject): Timetable {
    val station = parseStopJson(
        json.optJSONObject("station")
            ?: JSONObject().put("id", json.optString("stationId")).put("name", json.optString("stationName")),
    ) ?: Stop(json.optString("stationId", "station"), json.optString("stationName", "Station"))
    return Timetable(
        station = station,
        date = json.optString("date"),
        journeys = (json.optJSONArray("journeys") ?: JSONArray()).objects().mapNotNull(::parseJourneyJson),
        savedAt = json.optLongOrNull("savedAt"),
        completeness = json.optString("completeness").takeIf { it.isNotBlank() && it != "null" },
        requestedStationId = json.optNullableString("requestedStationId"),
        requestedTime = json.optNullableString("requestedTime"),
        nextTime = json.optNullableString("nextTime"),
    )
}

internal fun encodeTimetableJson(value: Timetable): JSONObject = JSONObject()
    .put("station", encodeStopJson(value.station))
    .put("date", value.date)
    .put("journeys", encodeArray(value.journeys.map(::encodeJourneyJson)))
    .put("savedAt", value.savedAt ?: JSONObject.NULL)
    .put("completeness", value.completeness ?: JSONObject.NULL)
    .put("requestedStationId", value.requestedStationId ?: JSONObject.NULL)
    .put("requestedTime", value.requestedTime ?: JSONObject.NULL)
    .put("nextTime", value.nextTime ?: JSONObject.NULL)

internal fun encodeJourneyJson(value: Journey): JSONObject = JSONObject()
    .put("id", value.id)
    .put("line", value.line)
    .put("destination", value.destination)
    .put("mode", value.mode.name.lowercase())
    .put("calls", encodeArray(value.calls.map { call ->
        JSONObject()
            .put("stop", encodeStopJson(call.stop))
            .put("time", call.time ?: JSONObject.NULL)
            .put("line", call.line ?: JSONObject.NULL)
            .put("platform", call.platform ?: JSONObject.NULL)
            .put("arrivalPlatform", call.arrivalPlatform ?: JSONObject.NULL)
            .put("departurePlatform", call.departurePlatform ?: JSONObject.NULL)
            .put("isTransfer", call.isTransfer)
            .put("transferToLine", call.transferToLine ?: JSONObject.NULL)
            .put("mode", call.mode?.name?.lowercase() ?: JSONObject.NULL)
    }))
    .put("platform", value.platform ?: JSONObject.NULL)
    .put("status", value.status)
    .put("departure", value.departure ?: JSONObject.NULL)
    .put("expected", value.expected ?: JSONObject.NULL)
    .put("serviceDate", value.serviceDate ?: JSONObject.NULL)
    .put("source", value.source ?: JSONObject.NULL)
    .put("arrival", value.arrival ?: JSONObject.NULL)
    .put("durationMinutes", value.durationMinutes ?: JSONObject.NULL)
    .put("occupancy", value.occupancy ?: JSONObject.NULL)
    .put("fare", value.fare ?: JSONObject.NULL)
    .put("isPeak", value.isPeak ?: JSONObject.NULL)
    .put("destinationStopId", value.destinationStopId ?: JSONObject.NULL)
    .put("path", JSONArray().apply {
        value.path.forEach { (lat, lon) ->
            put(JSONArray().put(lat).put(lon))
        }
    })
    .put("legs", encodeArray(value.legs.map {
        JSONObject()
            .put("mode", it.mode)
            .put("line", it.line)
            .put("from", it.from ?: JSONObject.NULL)
            .put("to", it.to ?: JSONObject.NULL)
            .put("departure", it.departure ?: JSONObject.NULL)
            .put("arrival", it.arrival ?: JSONObject.NULL)
            .put("platform", it.platform ?: JSONObject.NULL)
            .put("arrivalPlatform", it.arrivalPlatform ?: JSONObject.NULL)
            .put("tripId", it.tripId ?: JSONObject.NULL)
            .put("source", it.source ?: JSONObject.NULL)
            .put("serviceDate", it.serviceDate ?: JSONObject.NULL)
    }))

internal fun encodeStopJson(value: Stop): JSONObject = JSONObject()
    .put("id", value.id)
    .put("name", value.name)
    .put("lat", value.lat ?: JSONObject.NULL)
    .put("lon", value.lon ?: JSONObject.NULL)
    .put("mode", value.mode?.name?.lowercase() ?: JSONObject.NULL)
    .put("modes", encodeArray(value.modes.map { it.name.lowercase() }))
    .put("distanceMeters", value.distanceMeters ?: JSONObject.NULL)
    .put("isHub", value.isHub)

private val DEBUG_LOCALHOST_BASE_REGEX = Regex("""^http://(?:127\.0\.0\.1|10\.0\.2\.2):\d+(?:/.*)?$""")
private val HTTPS_BASE_REGEX = Regex("""^https://[a-zA-Z0-9.-]+(?::\d+)?(?:/.*)?$""")

internal fun isAllowedBaseUrl(url: String, isDebug: Boolean): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    if (HTTPS_BASE_REGEX.matches(trimmed)) return true
    return isDebug && DEBUG_LOCALHOST_BASE_REGEX.matches(trimmed)
}

private fun isAllowedUrl(url: URL, isDebug: Boolean): Boolean {
    if (url.protocol.equals("https", ignoreCase = true)) return true
    return isDebug &&
        url.protocol.equals("http", ignoreCase = true) &&
        (url.host == "127.0.0.1" || url.host == "10.0.2.2") &&
        url.port > 0
}

private val NON_STOP_ID_REGEX = Regex("^(?:streetID|poiID|suburbID):", RegexOption.IGNORE_CASE)
private val METRO_LINE_REGEX = Regex("^M\\d+$", RegexOption.IGNORE_CASE)
private val LIGHT_RAIL_LINE_REGEX = Regex("^L\\d+$", RegexOption.IGNORE_CASE)
private val FERRY_LINE_REGEX = Regex("^F\\d+$", RegexOption.IGNORE_CASE)
private val NIGHT_RIDE_REGEX = Regex("^N\\d+", RegexOption.IGNORE_CASE)
private val NUMERIC_BUS_REGEX = Regex("^\\d+[A-Z]?$", RegexOption.IGNORE_CASE)
private val STREET_BUS_NAME_REGEX = Regex("\\b(?:opp|near|at|before|after)\\b", RegexOption.IGNORE_CASE)

private val RAW_TFNSW_EXACT_REGEX = Regex(
    """^(?:\..*|nsw:\S*|sj\d+-\S*|streetID:\S*|poiID:\S*|suburbID:\S*|G?\d{5,}|LRA\d+|SD\d+|[A-Za-z0-9-]+\.[A-Za-z0-9/._-]+)$""",
    RegexOption.IGNORE_CASE,
)
private val RAW_TFNSW_TOKEN_DETECT_REGEX = Regex(
    """Unit\s+\d+|tripId|\.ES\d+|\bLoc\b|\bSdgs\b|\bDIST\b|\bnsw:\S+|\bsj\d+-\S+""",
    RegexOption.IGNORE_CASE,
)

internal fun isRawTfnswToken(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.startsWith(".")) return true
    if (RAW_TFNSW_EXACT_REGEX.matches(trimmed)) return true
    if (RAW_TFNSW_TOKEN_DETECT_REGEX.containsMatchIn(trimmed)) return true
    return false
}

internal fun sanitizeRiderText(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || isRawTfnswToken(trimmed)) return ""
    return trimmed.replace(Regex("""\s{2,}"""), " ")
}

internal fun isNonStopId(id: String): Boolean = NON_STOP_ID_REGEX.containsMatchIn(id.trim())

internal fun parseTfnswProductClass(value: Int): VehicleMode? = when (value) {
    1 -> VehicleMode.TRAIN
    2 -> VehicleMode.METRO
    4 -> VehicleMode.LIGHT_RAIL
    5, 6, 7, 11 -> VehicleMode.BUS
    9 -> VehicleMode.FERRY
    else -> null
}

internal fun parseModeStringOrNull(raw: String): VehicleMode? {
    val lowered = raw.trim().lowercase()
    return when {
        lowered.isEmpty() -> null
        lowered == "train" || lowered == "rail" -> VehicleMode.TRAIN
        lowered == "metro" -> VehicleMode.METRO
        lowered == "lightrail" || lowered == "light_rail" || lowered == "light rail" -> VehicleMode.LIGHT_RAIL
        lowered == "ferry" -> VehicleMode.FERRY
        lowered == "bus" || lowered.contains("nightride") || lowered == "coach" -> VehicleMode.BUS
        else -> null
    }
}

private fun parseVehicleModeOrNull(line: String): VehicleMode? {
    val trimmed = line.trim()
    return when {
        trimmed.isEmpty() -> null
        METRO_LINE_REGEX.matches(trimmed) -> VehicleMode.METRO
        LIGHT_RAIL_LINE_REGEX.matches(trimmed) -> VehicleMode.LIGHT_RAIL
        FERRY_LINE_REGEX.matches(trimmed) -> VehicleMode.FERRY
        trimmed.contains("nightride", ignoreCase = true) ||
            NIGHT_RIDE_REGEX.containsMatchIn(trimmed) ||
            NUMERIC_BUS_REGEX.matches(trimmed) -> VehicleMode.BUS
        else -> null
    }
}

internal fun parseVehicleMode(raw: String, line: String): VehicleMode {
    val explicit = parseModeStringOrNull(raw)
    if (explicit != null) return explicit
    return parseVehicleModeOrNull(line) ?: VehicleMode.TRAIN
}

internal fun inferStopModeFromName(name: String, id: String = ""): VehicleMode? {
    val lower = name.trim().lowercase()
    if (lower.isEmpty()) return null
    val isStreetBus = STREET_BUS_NAME_REGEX.containsMatchIn(lower) || id.trim().startsWith("G", ignoreCase = true)
    if (isStreetBus) return VehicleMode.BUS
    return when {
        lower.contains("wharf") || lower.contains("ferry") -> VehicleMode.FERRY
        lower.contains("light rail") -> VehicleMode.LIGHT_RAIL
        lower.contains("metro") -> VehicleMode.METRO
        lower.contains("station") -> VehicleMode.TRAIN
        lower.contains("stand ") || lower.contains("bus") -> VehicleMode.BUS
        else -> null
    }
}

internal fun parseStopJson(json: JSONObject): Stop? {
    val nested = json.optJSONObject("stop")
    if (nested != null) return parseStopJson(nested)
    val props = json.optJSONObject("properties")
    val rawName = props?.optNullableString("STOP_NAME_WITH_PLACE")
        ?: props?.optNullableString("STOP_NAME")
        ?: json.optNullableString("name")
        ?: json.optNullableString("stopName")
        ?: json.optNullableString("disassembledName")?.takeUnless { it.startsWith("undefined", ignoreCase = true) }
        ?: ""
    val id = json.optString("id").ifBlank { json.optString("stopId") }.trim()
    if (rawName.isBlank() && id.isBlank()) return null

    val sanitized = sanitizeRiderText(rawName)
    val displayName = when {
        sanitized.isNotBlank() && sanitized != id -> sanitized
        rawName.isNotBlank() && !isRawTfnswToken(rawName) && rawName != id -> rawName.trim()
        rawName.isNotBlank() && !isRawTfnswToken(rawName) -> rawName.trim()
        else -> "Transit Stop"
    }

    val coordinate = json.optJSONArray("coord")
    val explicitLat = json.optDoubleOrNull("lat") ?: json.optDoubleOrNull("latitude")
    val explicitLon = json.optDoubleOrNull("lon") ?: json.optDoubleOrNull("longitude")
    // TfNSW EPSG:4326 coord arrays are [lat, lon]; reject projected MGA coordinates outside WGS84.
    val candidateLat = explicitLat ?: coordinate?.optDoubleOrNull(0)
    val candidateLon = explicitLon ?: coordinate?.optDoubleOrNull(1)
    val validLat = candidateLat?.takeIf { it in -90.0..90.0 && candidateLon != null && candidateLon in -180.0..180.0 }
    val validLon = candidateLon?.takeIf { it in -180.0..180.0 && candidateLat != null && candidateLat in -90.0..90.0 }

    val explicitMode = json.optNullableString("mode")?.let(::parseModeStringOrNull)
    val collectedModes = mutableListOf<VehicleMode>()
    fun collectModesFrom(obj: JSONObject) {
        obj.optJSONArray("modes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.opt(i)
                when (item) {
                    is Number -> parseTfnswProductClass(item.toInt())?.let(collectedModes::add)
                    is String -> {
                        val intVal = item.toIntOrNull()
                        val parsed = if (intVal != null) parseTfnswProductClass(intVal) else parseModeStringOrNull(item)
                        parsed?.let(collectedModes::add)
                    }
                }
            }
        }
        obj.optJSONArray("productClasses")?.let { arr ->
            for (i in 0 until arr.length()) {
                val num = arr.optInt(i, Int.MIN_VALUE)
                if (num != Int.MIN_VALUE) parseTfnswProductClass(num)?.let(collectedModes::add)
            }
        }
    }
    collectModesFrom(json)
    json.optJSONArray("assignedStops")?.objects()?.forEach(::collectModesFrom)

    val disassembledHint = json.optNullableString("disassembledName").orEmpty()
    val inferredMode = inferStopModeFromName(displayName, id) ?: inferStopModeFromName(disassembledHint, id)
    val mergedModes = buildList {
        explicitMode?.let(::add)
        addAll(collectedModes)
        if (isEmpty() && inferredMode != null) add(inferredMode)
    }.distinct()

    val primaryMode = explicitMode
        ?: mergedModes.minByOrNull { modeHubRank(it) }
        ?: inferredMode

    val distanceMeters = json.optDoubleOrNull("distanceMeters")?.toInt()?.takeIf { it >= 0 }
    val isStreetBus = STREET_BUS_NAME_REGEX.containsMatchIn(displayName) || id.startsWith("G", ignoreCase = true)
    val isHub = json.optBooleanOrNull("isHub") ?: (
        !isStreetBus && (
            mergedModes.any { it != VehicleMode.BUS } ||
                displayName.contains("station", ignoreCase = true) ||
                displayName.contains("wharf", ignoreCase = true) ||
                displayName.contains("interchange", ignoreCase = true) ||
                displayName.contains("light rail", ignoreCase = true)
            )
        )

    return Stop(
        id = id.ifBlank { displayName },
        name = displayName,
        lat = validLat,
        lon = validLon,
        mode = primaryMode,
        modes = mergedModes,
        distanceMeters = distanceMeters,
        isHub = isHub,
    )
}

private fun modeHubRank(mode: VehicleMode): Int = when (mode) {
    VehicleMode.TRAIN -> 0
    VehicleMode.METRO -> 1
    VehicleMode.FERRY -> 2
    VehicleMode.LIGHT_RAIL -> 3
    VehicleMode.BUS -> 4
}

private fun String.urlEncoded() = URLEncoder.encode(this, StandardCharsets.UTF_8.name())

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

private fun JSONArray.optDoubleOrNull(index: Int): Double? = if (index < 0 || index >= length() || isNull(index)) null else optDouble(index).takeIf(Double::isFinite)

private fun JSONObject.optDoubleOrNull(name: String): Double? = if (!has(name) || isNull(name)) null else optDouble(name).takeIf(Double::isFinite)

private fun JSONObject.optIntOrNull(name: String): Int? = if (!has(name) || isNull(name)) null else optInt(name)

private fun JSONObject.optLongOrNull(name: String): Long? = if (!has(name) || isNull(name)) null else optLong(name)

private fun JSONObject.optBooleanOrNull(name: String): Boolean? = if (!has(name) || isNull(name)) null else optBoolean(name)

private fun JSONObject.optNullableString(name: String): String? = if (!has(name) || isNull(name)) null else optString(name).takeIf(String::isNotBlank)

private fun <T> encodeArray(values: List<T>): JSONArray = JSONArray().also { array -> values.forEach { array.put(it) } }
