package com.nextsignal.transit

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder
import java.net.URL
import java.nio.charset.StandardCharsets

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
    val arrivalPlatform: String? = null,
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
)

data class VehicleSnapshot(val vehicles: List<Vehicle>, val fetchedAt: Long? = null)

data class SignalPreferences(val theme: String = "Light", val timeFormat: String = "24-hour", val notifications: Boolean = false)

sealed class SignalException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class Http(val statusCode: Int, message: String) : SignalException(message)
    class Connection(message: String, cause: Throwable? = null) : SignalException(message, cause)
    class InvalidResponse(message: String, cause: Throwable? = null) : SignalException(message, cause)
}

/** One client for the Next Signal backend and durable, on-device rider data. */
class SignalRepository(
    context: Context,
    baseUrl: String = BuildConfig.SIGNAL_API_BASE,
) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val rootUrl = baseUrl.trim().trimEnd('/')
    val isDemo: Boolean get() = rootUrl.isBlank()

    init {
        require(rootUrl.isEmpty() || isAllowedBaseUrl(rootUrl, BuildConfig.DEBUG)) {
            "SignalRepository requires an HTTPS base URL (or debug localhost)."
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

    fun savedCommutes(): List<SavedCommute> = parseArray(prefs.getString(KEY_SAVED_COMMUTES, null)) { parseCommute(it) }

    fun saveCommute(commute: SavedCommute) {
        val existing = savedCommutes().filterNot {
            it.origin.id == commute.origin.id && it.destination.id == commute.destination.id
        }
        val updated = (listOf(commute) + existing).take(MAX_SAVED_COMMUTES)
        prefs.edit { putString(KEY_SAVED_COMMUTES, encodeArray(updated.map(::encodeCommute)).toString()) }
    }

    fun removeCommute(id: String) {
        val updated = savedCommutes().filterNot { it.id == id }
        prefs.edit { putString(KEY_SAVED_COMMUTES, encodeArray(updated.map(::encodeCommute)).toString()) }
    }

    fun isOnboarded(): Boolean = prefs.getBoolean(KEY_ONBOARDED, true)

    fun setOnboarded(value: Boolean) {
        prefs.edit { putBoolean(KEY_ONBOARDED, value) }
    }

    suspend fun nearbyStops(lat: Double, lon: Double): List<Stop> {
        if (isDemo) return emptyList()
        val response = getJson("/api/mobile/nearby", mapOf("lat" to lat.toString(), "lon" to lon.toString()))
        return (response.optJSONArray("stops") ?: JSONArray()).objects().mapNotNull(::parseStop)
    }

    suspend fun stops(query: String): List<Stop> {
        if (isDemo) return SignalDemo.stops(query)
        val response = getJson("/api/stop-finder", mapOf("query" to query))
        return (response.optJSONArray("locations") ?: JSONArray()).objects()
            .mapNotNull(::parseStop)
            .filterNot { isNonStopId(it.id) }
    }

    suspend fun alerts(): List<ServiceAlert> {
        if (isDemo) return emptyList()
        val response = getJson("/api/mobile/alerts")
        return (response.optJSONArray("alerts") ?: response.optJSONArray("items") ?: JSONArray())
            .objects()
            .mapIndexedNotNull(::parseAlert)
    }

    suspend fun departures(station: String): List<Journey> {
        if (isDemo) return SignalDemo.departures(station)
        val loaded = parseJourneys(getJson("/api/mobile/departures", mapOf("station" to station)))
        prefs.edit { putString(departuresCacheKey(station), encodeArray(loaded.map(::encodeJourney)).toString()) }
        return loaded
    }

    /** Last successful result for instant station reopen while the live request refreshes. */
    fun cachedDepartures(station: String): List<Journey> =
        if (isDemo) SignalDemo.departures(station)
        else parseArray(prefs.getString(departuresCacheKey(station), null)) { parseJourney(it) }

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
            mode?.let {
                put(
                    "mode",
                    when (it) {
                        VehicleMode.TRAIN -> "train"
                        VehicleMode.METRO -> "metro"
                        VehicleMode.LIGHT_RAIL -> "lightRail"
                        VehicleMode.BUS -> "bus"
                        VehicleMode.FERRY -> "ferry"
                    },
                )
            }
        }
        return parseJourneys(getJson("/api/mobile/journeys", params))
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
            mode?.let { put("mode", if (it == VehicleMode.LIGHT_RAIL) "lightRail" else it.name.lowercase()) }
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
        val cacheKey = "$KEY_LAST_VEHICLES:${mode?.name.orEmpty()}:${tripId.orEmpty()}"
        return try {
            val response = getJson("/api/mobile/vehicles", params)
            val fetchedAt = response.optLongOrNull("fetchedAt")
            val snapshot = VehicleSnapshot(
                vehicles = (response.optJSONArray("vehicles") ?: JSONArray()).objects().mapNotNull(::parseVehicle),
                fetchedAt = fetchedAt,
            )
            prefs.edit { putString(cacheKey, encodeVehicleSnapshot(snapshot).toString()) }
            snapshot
        } catch (error: SignalException) {
            readLastVehicleSnapshot(cacheKey) ?: throw error
        }
    }

    suspend fun timetable(station: String, date: String): Timetable {
        if (isDemo) return SignalDemo.timetable(station, date)
        return parseTimetable(getJson("/api/mobile/timetable", mapOf("station" to station, "date" to date)))
    }

    fun savedTimetables(): List<Timetable> = parseArray(prefs.getString(KEY_TIMETABLES, null)) { parseTimetable(it) }

    fun saveTimetable(timetable: Timetable) {
        val normalized = timetable.copy(savedAt = System.currentTimeMillis())
        val key = timetableKey(normalized.station.id, normalized.date)
        val updated = savedTimetables().filterNot { timetableKey(it.station.id, it.date) == key } + normalized
        prefs.edit { putString(KEY_TIMETABLES, encodeArray(updated.map(::encodeTimetable)).toString()) }
    }

    fun removeTimetable(stationId: String, date: String) {
        val key = timetableKey(stationId, date)
        val updated = savedTimetables().filterNot { timetableKey(it.station.id, it.date) == key }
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
        val key = journey.id.ifBlank { "${journey.line}|${journey.departure}|${journey.destination}" }
        val existing = favorites()
        val updated = if (existing.any { (it.id.ifBlank { "${it.line}|${it.departure}|${it.destination}" }) == key }) {
            existing.filterNot { (it.id.ifBlank { "${it.line}|${it.departure}|${it.destination}" }) == key }
        } else {
            existing + journey
        }
        prefs.edit { putString(KEY_FAVORITES, encodeArray(updated.map(::encodeJourney)).toString()) }
    }

    private suspend fun getJson(path: String, params: Map<String, String> = emptyMap()): JSONObject = withContext(Dispatchers.IO) {
        if (!isAllowedBaseUrl(rootUrl, BuildConfig.DEBUG)) {
            throw SignalException.Connection("Insecure server URL rejected")
        }
        val query = params.entries.joinToString("&") { (key, value) -> "${key.urlEncoded()}=${value.urlEncoded()}" }
        val pathWithQuery = if (query.isEmpty()) path else "$path?$query"
        val url = URL(rootUrl + pathWithQuery)
        if (!isAllowedUrl(url, BuildConfig.DEBUG)) {
            throw SignalException.Connection("Insecure request protocol rejected")
        }
        val startNs = System.nanoTime()
        val connection = try {
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                useCaches = false
            }
        } catch (error: Exception) {
            logHttpDebug("GET", pathWithQuery, null, startNs)
            throw SignalException.Connection("Could not connect to the Next Signal server", error)
        }
        try {
            val status = connection.responseCode
            logHttpDebug("GET", pathWithQuery, status, startNs)
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw SignalException.Http(status, "Next Signal returned HTTP $status")
            try {
                JSONObject(body)
            } catch (error: JSONException) {
                throw SignalException.InvalidResponse("Next Signal returned invalid JSON", error)
            }
        } catch (error: SignalException) {
            throw error
        } catch (error: Exception) {
            logHttpDebug("GET", pathWithQuery, null, startNs)
            throw SignalException.Connection("Could not load current transport data", error)
        } finally {
            connection.disconnect()
        }
    }

    private fun logHttpDebug(method: String, pathWithQuery: String, status: Int?, startNs: Long) {
        if (!BuildConfig.DEBUG) return
        val durationMs = (System.nanoTime() - startNs) / 1_000_000L
        val statusText = status?.toString() ?: "ERR"
        runCatching { Log.d("SignalHttp", "$method $pathWithQuery -> $statusText (${durationMs}ms)") }
    }

    private fun readLastVehicleSnapshot(cacheKey: String): VehicleSnapshot? = try {
        prefs.getString(cacheKey, null)?.let { parseVehicleSnapshot(JSONObject(it)) }
    } catch (_: Exception) { null }

    private fun parseJourneys(json: JSONObject): List<Journey> =
        (json.optJSONArray("journeys") ?: JSONArray()).objects().mapNotNull(::parseJourney)

    private fun parseJourney(json: JSONObject): Journey? {
        val legs = json.optJSONArray("legs")
        if (legs != null && legs.objects().any { it.has("transportation") } && !json.has("line")) {
            return parseLegacyJourney(json, legs)
        }
        val line = json.optString("line").ifBlank { json.optString("route") }
        val destination = json.optString("destination")
        val calls = (json.optJSONArray("calls") ?: json.optJSONArray("stops") ?: JSONArray())
            .objects().mapNotNull(::parseCall)
        if (line.isBlank() && destination.isBlank() && calls.isEmpty()) return null
        val mode = parseMode(json.optString("mode"), line)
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
                    arrivalPlatform = it.optNullableString("arrivalPlatform")?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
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
        )
    }

    private fun parseLegacyJourney(journey: JSONObject, legs: JSONArray): Journey? {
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
                val origStop = parseStop(origin) ?: continue
                calls += Call(
                    stop = origStop,
                    time = origin.optString("departureTimeEstimated").ifBlank { origin.optString("departureTimePlanned") }.ifBlank { null },
                    line = serviceName.ifBlank { null },
                    mode = legMode,
                )
            }
            val sequence = leg.optJSONArray("stopSequence")
            sequence?.objects()?.forEach { stopJson ->
                val stop = parseStop(stopJson) ?: return@forEach
                val time = stopJson.optString("arrivalTimeEstimated")
                    .ifBlank { stopJson.optString("arrivalTimePlanned") }
                    .ifBlank { stopJson.optString("departureTimePlanned") }
                    .ifBlank { null }
                if (calls.lastOrNull()?.stop?.id != stop.id) {
                    calls += Call(stop = stop, time = time, line = serviceName.ifBlank { null }, mode = legMode)
                }
            }
            val destinationStop = parseStop(end)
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

    private fun parseCall(json: JSONObject): Call? {
        val stop = json.optJSONObject("stop")?.let(::parseStop) ?: parseStop(json) ?: return null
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

    private fun parseVehicle(json: JSONObject): Vehicle? {
        val lat = json.optDoubleOrNull("lat") ?: json.optDoubleOrNull("latitude") ?: return null
        val lon = json.optDoubleOrNull("lon") ?: json.optDoubleOrNull("longitude") ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val route = json.optNullableString("route")
        val mode = parseMode(json.optString("mode"), json.optString("line").ifBlank { route.orEmpty() })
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

    private fun parseTimetable(json: JSONObject): Timetable {
        val station = parseStop(json.optJSONObject("station") ?: JSONObject().put("id", json.optString("stationId")).put("name", json.optString("stationName")))
            ?: Stop(json.optString("stationId", "station"), json.optString("stationName", "Station"))
        return Timetable(
            station = station,
            date = json.optString("date"),
            journeys = (json.optJSONArray("journeys") ?: JSONArray()).objects().mapNotNull(::parseJourney),
            savedAt = json.optLongOrNull("savedAt"),
            completeness = json.optString("completeness").takeIf { it.isNotBlank() && it != "null" },
        )
    }

    private fun parseVehicleSnapshot(json: JSONObject) = VehicleSnapshot(
        (json.optJSONArray("vehicles") ?: JSONArray()).objects().mapNotNull(::parseVehicle),
        json.optLongOrNull("fetchedAt"),
    )

    private fun encodeTimetable(value: Timetable) = JSONObject()
        .put("station", encodeStop(value.station))
        .put("date", value.date)
        .put("journeys", encodeArray(value.journeys.map(::encodeJourney)))
        .put("savedAt", value.savedAt ?: JSONObject.NULL)
        .put("completeness", value.completeness ?: JSONObject.NULL)

    private fun encodeJourney(value: Journey) = JSONObject()
        .put("id", value.id).put("line", value.line).put("destination", value.destination)
        .put("mode", value.mode.name.lowercase()).put("calls", encodeArray(value.calls.map { call ->
            JSONObject()
                .put("stop", encodeStop(call.stop))
                .put("time", call.time ?: JSONObject.NULL)
                .put("line", call.line ?: JSONObject.NULL)
                .put("platform", call.platform ?: JSONObject.NULL)
                .put("arrivalPlatform", call.arrivalPlatform ?: JSONObject.NULL)
                .put("departurePlatform", call.departurePlatform ?: JSONObject.NULL)
                .put("isTransfer", call.isTransfer)
                .put("transferToLine", call.transferToLine ?: JSONObject.NULL)
                .put("mode", call.mode?.name?.lowercase() ?: JSONObject.NULL)
        }))
        .put("platform", value.platform ?: JSONObject.NULL).put("status", value.status)
        .put("departure", value.departure ?: JSONObject.NULL).put("expected", value.expected ?: JSONObject.NULL)
        .put("serviceDate", value.serviceDate ?: JSONObject.NULL).put("source", value.source ?: JSONObject.NULL)
        .put("arrival", value.arrival ?: JSONObject.NULL).put("durationMinutes", value.durationMinutes ?: JSONObject.NULL)
        .put("occupancy", value.occupancy ?: JSONObject.NULL)
        .put("fare", value.fare ?: JSONObject.NULL)
        .put("isPeak", value.isPeak ?: JSONObject.NULL)
        .put("path", JSONArray().apply {
            value.path.forEach { (lat, lon) ->
                put(JSONArray().put(lat).put(lon))
            }
        })
        .put("legs", encodeArray(value.legs.map {
            JSONObject().put("mode", it.mode).put("line", it.line)
                .put("from", it.from).put("to", it.to).put("departure", it.departure).put("arrival", it.arrival)
                .put("arrivalPlatform", it.arrivalPlatform ?: JSONObject.NULL)
        }))

    private fun encodeStop(value: Stop) = JSONObject()
        .put("id", value.id)
        .put("name", value.name)
        .put("lat", value.lat ?: JSONObject.NULL)
        .put("lon", value.lon ?: JSONObject.NULL)
        .put("mode", value.mode?.name?.lowercase() ?: JSONObject.NULL)
        .put("modes", encodeArray(value.modes.map { it.name.lowercase() }))
        .put("distanceMeters", value.distanceMeters ?: JSONObject.NULL)
        .put("isHub", value.isHub)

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

    private fun encodeVehicleSnapshot(value: VehicleSnapshot) = JSONObject()
        .put("vehicles", encodeArray(value.vehicles.map { vehicle ->
            JSONObject().put("id", vehicle.id).put("tripId", vehicle.tripId).put("mode", vehicle.mode.name.lowercase())
                .put("lat", vehicle.lat).put("lon", vehicle.lon)
                .put("observedAt", vehicle.observedAt ?: JSONObject.NULL).put("stopId", vehicle.stopId ?: JSONObject.NULL)
                .put("stopSequence", vehicle.stopSequence ?: JSONObject.NULL).put("currentStatus", vehicle.currentStatus ?: JSONObject.NULL)
                .put("serviceDate", vehicle.serviceDate ?: JSONObject.NULL).put("source", vehicle.source ?: JSONObject.NULL)
                .put("occupancy", vehicle.occupancy ?: JSONObject.NULL)
                .put("route", vehicle.route ?: JSONObject.NULL)
                .put("label", vehicle.label ?: JSONObject.NULL)
                .put("locationLabel", vehicle.locationLabel ?: JSONObject.NULL)
        }))
        .put("fetchedAt", value.fetchedAt ?: JSONObject.NULL)

    private fun parseMode(raw: String, line: String): VehicleMode = parseVehicleMode(raw, line)

    private fun <T> parseArray(raw: String?, parser: (JSONObject) -> T?): List<T> = try {
        JSONArray(raw ?: "[]").objects().mapNotNull(parser)
    } catch (_: JSONException) { emptyList() }

    private fun timetableKey(stationId: String, date: String) = "$stationId|$date"

    private companion object {
        const val PREFS = "next_signal_local_data"
        const val KEY_TIMETABLES = "saved_timetables"
        const val KEY_FAVORITES = "favorite_journeys"
        const val KEY_PREFERENCES = "rider_preferences"
        const val KEY_LAST_VEHICLES = "last_vehicle_snapshot"
        const val KEY_ONBOARDED = "onboarding_complete"
        const val KEY_SAVED_COMMUTES = "saved_commutes"
        const val KEY_HOME_STATION = "home_station"
        const val KEY_WORK_STATION = "work_station"
        const val MAX_SAVED_COMMUTES = 8
        const val DEFAULT_VEHICLE_LIMIT = 120
        const val MAX_VEHICLE_LIMIT = 200
        const val CONNECT_TIMEOUT_MS = 5_000
        const val READ_TIMEOUT_MS = 7_000
    }

    private fun departuresCacheKey(station: String) = "departures:${station.trim().lowercase()}"
}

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
private val RAW_TFNSW_FRAGMENT_REGEX = Regex(
    """(?:^|\s)(?:Unit\s*\w+|tripId\S*|\.ES\S*|Loc|Sdgs|DIST|nsw:\S+|sj\d+-\S+)(?=\s|$)|\.ES\d+\S*""",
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
