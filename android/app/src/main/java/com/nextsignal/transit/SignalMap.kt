package com.nextsignal.transit

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate as animateFloatValue
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import java.time.Instant
import java.time.OffsetDateTime
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.Polyline
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import kotlin.math.abs
import kotlin.math.max

private const val MAP_STYLE_DARK = "https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json"
private const val MAP_STYLE_LIGHT = "https://tiles.openfreemap.org/styles/positron"
private val RAW_CODE_REGEX = Regex(
    """(?:^|\s)(?:Unit\s*\w+|Loc|Sdgs|DIST|Car|Exit|tripId\S*)(?=\s|$)|^\.\S+|(?:\.ES\d+\S*)""",
    RegexOption.IGNORE_CASE,
)
private val TRAILING_STATION_REGEX = Regex("\\s+Station$", RegexOption.IGNORE_CASE)
private val DARK_MODE_FALLBACK_LINE_COLOR = Color(0xFFE5E7EB)

private data class RouteRenderSignature(
    val callsKey: List<String>,
    val pathSize: Int,
    val activeIndex: Int?,
    val animate: Boolean,
    val isDark: Boolean,
    val stopsKey: List<String>,
    val defaultMode: String,
)

internal data class IndexedStopPoint(
    val call: Call,
    val originalIndex: Int,
    val lat: Double,
    val lon: Double,
)

internal fun validStopPointsWithCalls(calls: List<Call>): List<IndexedStopPoint> =
    calls.mapIndexedNotNull { index, call ->
        val lat = call.stop.lat
        val lon = call.stop.lon
        if (lat != null && lon != null && lat.isFinite() && lon.isFinite() &&
            lat in -90.0..90.0 && lon in -180.0..180.0
        ) {
            IndexedStopPoint(call = call, originalIndex = index, lat = lat, lon = lon)
        } else {
            null
        }
    }

internal fun isVehicleFresh(observedAt: Long?, nowMs: Long = System.currentTimeMillis()): Boolean =
    observedAt != null && (nowMs - observedAt) <= 90_000L

internal fun formatFeedDisplayName(feedKey: String): String? {
    val normalized = feedKey.trim().lowercase()
    if (normalized.isEmpty()) return null
    return when {
        normalized == "lightrail_iw" || normalized == "lightrail/innerwest" -> "L1 Inner West"
        normalized == "lightrail_cbd" || normalized == "lightrail_cbdse" || normalized == "lightrail/cbdandse" -> "L2/L3 CBD & South East"
        normalized == "lightrail_parra" || normalized == "lightrail_p" || normalized == "lightrail/parramatta" -> "L4 Parramatta"
        normalized.startsWith("lightrail") -> "Light Rail"
        normalized == "sydneytrains" || normalized == "trains" -> "Sydney Trains"
        normalized == "metro" -> "Sydney Metro"
        normalized == "ferries" -> "Sydney Ferries"
        normalized == "buses" -> "Sydney Buses"
        else -> {
            val cleaned = sanitizeRiderText(feedKey.replace('_', ' ').replace('/', ' '))
            cleaned.takeIf { it.isNotBlank() && it.any(Char::isLetter) }
        }
    }
}

internal fun formatUnavailableFeedsNotice(unavailableFeeds: List<String>): String? {
    val names = unavailableFeeds.mapNotNull(::formatFeedDisplayName).distinct()
    if (names.isEmpty()) return null
    return if (names.size == 1) {
        "${names.first()} live positions are currently unavailable"
    } else {
        "Live positions currently unavailable for: ${names.joinToString(", ")}"
    }
}

internal fun isModeAffectedByFeeds(mode: VehicleMode, unavailableFeeds: List<String>): Boolean {
    if (unavailableFeeds.isEmpty()) return false
    return unavailableFeeds.any { feed ->
        val norm = feed.trim().lowercase()
        when (mode) {
            VehicleMode.LIGHT_RAIL -> norm.startsWith("lightrail")
            VehicleMode.TRAIN -> norm == "sydneytrains" || norm == "trains"
            VehicleMode.METRO -> norm == "metro"
            VehicleMode.FERRY -> norm == "ferries"
            VehicleMode.BUS -> norm == "buses"
        }
    }
}

internal fun resolveRouteLineColor(line: String?, mode: String, isDark: Boolean, fallback: Color): Color {
    val raw = line?.let { officialLineColors(it, mode).first } ?: fallback
    return if (isDark && raw.luminance() < 0.08f) DARK_MODE_FALLBACK_LINE_COLOR else raw
}

/** Live route map plus a separately scrollable list of every stop in the journey. */
@Composable
fun LiveMapScreen(
    journey: Journey?,
    vehicles: List<Vehicle>,
    selected: Vehicle?,
    filter: VehicleMode?,
    onFilterChange: (VehicleMode?) -> Unit,
    onVehicleSelect: (Vehicle) -> Unit,
    onTimetable: () -> Unit,
    isDemo: Boolean,
    modifier: Modifier = Modifier,
    isDark: Boolean = false,
    focusedVehicle: Vehicle? = null,
    onClearFocus: () -> Unit = {},
    nearbyStops: List<Stop> = emptyList(),
    currentStation: Stop? = null,
    onCameraIdle: (Double, Double, Double, Double, Double) -> Unit = { _, _, _, _, _ -> },
    mapViewport: MapViewport? = null,
    snapshotFetchedAt: Long? = null,
    unavailableFeeds: List<String> = emptyList(),
    vehicleError: String? = null,
    onRetryVehicles: () -> Unit = {},
    onStopTracking: () -> Unit = {},
    onDiagramModeChange: (Boolean) -> Unit = {},
    enrichmentError: String? = null,
    serviceLastRefreshedAt: Long? = null,
    serviceRefreshError: String? = null,
) {
    var localViewport by remember { mutableStateOf<MapViewport?>(null) }
    var networkDiagram by remember { mutableStateOf(false) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val latestOnDiagramModeChange by rememberUpdatedState(onDiagramModeChange)

    LaunchedEffect(Unit) {
        while (true) {
            delay(5_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    LaunchedEffect(networkDiagram) {
        latestOnDiagramModeChange(networkDiagram)
    }
    DisposableEffect(Unit) {
        onDispose { latestOnDiagramModeChange(false) }
    }
    LaunchedEffect(currentStation?.id) {
        if (mapViewport == null) {
            localViewport = null
        }
    }

    val activeViewport = mapViewport ?: localViewport
    val routeCalls = journey?.calls.orEmpty()
    val visibleVehicles = remember(vehicles, filter) { vehicles.filter { filter == null || it.mode == filter } }
    val diagramVehicles = remember(vehicles) {
        vehicles.filter { it.mode == VehicleMode.TRAIN || it.mode == VehicleMode.METRO }
    }
    val activeFocus = if (journey == null) focusedVehicle else null
    val chosenVehicle = when {
        journey != null -> selected
        activeFocus != null -> activeFocus
        else -> selected?.takeIf { it in visibleVehicles }
    }
    val mapVehicles = when {
        journey != null -> listOfNotNull(chosenVehicle)
        activeFocus != null -> listOf(activeFocus)
        networkDiagram -> diagramVehicles
        activeViewport != null -> visibleVehicles
            .filter {
                it.lat in activeViewport.minLat..activeViewport.maxLat &&
                    it.lon in activeViewport.minLon..activeViewport.maxLon
            }
            .take(120)
        else -> visibleVehicles
            .filter { it.lat in -34.3..-33.4 && it.lon in 150.5..151.5 }
            .take(120)
    }
    val listVehicles = if (mapVehicles.isEmpty() && journey == null && visibleVehicles.isNotEmpty() && vehicleError == null) {
        visibleVehicles.take(20)
    } else mapVehicles
    val reportedStopIndex = remember(journey, chosenVehicle, isDemo, nowMs) {
        matchCurrentStop(journey, chosenVehicle, isDemo, nowMs)
    }
    val fresh = isVehicleFresh(chosenVehicle?.observedAt, nowMs)
    val estimatedSegment = remember(journey, chosenVehicle, fresh) {
        if (fresh && journey != null && chosenVehicle != null) estimateSegment(journey.calls, chosenVehicle) else null
    }
    val matchedStopIndex = reportedStopIndex ?: estimatedSegment
    val liveSegmentFraction = remember(journey, chosenVehicle, matchedStopIndex, fresh, isDemo, nowMs) {
        if (journey != null && matchedStopIndex != null && matchedStopIndex in 0 until routeCalls.lastIndex) {
            computeSegmentFraction(
                calls = routeCalls,
                segmentIndex = matchedStopIndex,
                vehicle = if (fresh || isDemo) chosenVehicle else null,
                nowMs = nowMs,
            )
        } else null
    }
    val animate = remember { ValueAnimator.areAnimatorsEnabled() }
    val defaultMode = journey?.mode?.name?.lowercase() ?: filter?.name?.lowercase() ?: "train"
    val unavailableNotice = remember(unavailableFeeds, journey) {
        val notice = formatUnavailableFeedsNotice(unavailableFeeds)
        when {
            notice == null -> null
            journey == null -> notice
            isModeAffectedByFeeds(journey.mode, unavailableFeeds) -> notice
            else -> null
        }
    }

    Column(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(
                    when {
                        journey != null -> Modifier.height(if (networkDiagram) 268.dp else 310.dp)
                        activeFocus != null -> Modifier.weight(1f)
                        else -> Modifier.weight(1.75f)
                    },
                )
                .clip(RoundedCornerShape(20.dp))
                .background(MaterialTheme.colorScheme.surface)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                .padding(14.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val title = journey?.let {
                        val from = cleanRiderLabel(
                            it.calls.firstOrNull()?.stop?.name?.substringBefore(','),
                        ).replace(TRAILING_STATION_REGEX, "").trim()
                        val fallbackLabel = extractLineCode(it.line, it.mode.name)
                        val callDest = cleanRiderLabel(it.calls.lastOrNull()?.stop?.name?.substringBefore(','))
                        val journeyDest = cleanRiderLabel(it.destination.substringBefore(','))
                        val to = (callDest.ifBlank { journeyDest }.ifBlank { fallbackLabel })
                            .replace(TRAILING_STATION_REGEX, "")
                            .ifBlank { fallbackLabel }
                        if (from.isBlank()) to else "$from → $to"
                    } ?: if (activeFocus == null && chosenVehicle == null) {
                        "Live map"
                    } else {
                        cleanVehicleLocation(chosenVehicle, routeCalls).let { raw ->
                            val cleanRoute = chosenVehicle?.route?.let(::sanitizeRiderText)?.takeIf { it.isNotBlank() }
                            if (raw == "En route" && chosenVehicle != null) {
                                when (chosenVehicle.mode) {
                                    VehicleMode.FERRY -> "Sydney Ferries"
                                    VehicleMode.LIGHT_RAIL -> "Light Rail"
                                    VehicleMode.METRO -> "Sydney Metro"
                                    VehicleMode.BUS -> cleanRoute?.let { "Route $it" } ?: "Sydney Buses"
                                    VehicleMode.TRAIN -> cleanRoute?.let { "$it Service" } ?: "Sydney Trains"
                                }
                            } else raw
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (journey != null) {
                            ModeBadge(journey.line, journey.legs.firstOrNull { it.mode != "walk" }?.mode ?: journey.mode.name)
                        }
                        Text(
                            title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val snapshotFresh = isVehicleFresh(snapshotFetchedAt, nowMs)
                        val dotColor = when {
                            isDemo -> MaterialTheme.colorScheme.outline
                            journey == null && activeFocus == null && chosenVehicle == null -> when {
                                snapshotFetchedAt != null && snapshotFresh && vehicleError == null -> Color(0xFF1E9E5A)
                                snapshotFetchedAt != null -> Color(0xFFD97706)
                                else -> MaterialTheme.colorScheme.outline
                            }
                            chosenVehicle == null -> MaterialTheme.colorScheme.outline
                            fresh -> Color(0xFF1E9E5A)
                            else -> Color(0xFFD97706)
                        }
                        val statusText = when {
                            isDemo -> "Demo data · illustrative locations"
                            journey == null && activeFocus == null && chosenVehicle == null -> when {
                                snapshotFetchedAt != null && snapshotFresh && vehicleError == null ->
                                    "Live · updated ${ageText(snapshotFetchedAt, nowMs)} ago"
                                snapshotFetchedAt != null ->
                                    "Snapshot ${ageText(snapshotFetchedAt, nowMs)} ago"
                                vehicleError != null -> "Positions unavailable"
                                else -> "Sydney live network"
                            }
                            chosenVehicle == null -> buildString {
                                append("Scheduled · live GPS pending")
                                if (journey != null && serviceLastRefreshedAt != null && serviceRefreshError == null) {
                                    append(" · checked ${ageText(serviceLastRefreshedAt, nowMs)} ago")
                                }
                            }
                            !fresh -> "Last seen ${ageText(chosenVehicle.observedAt, nowMs)} ago"
                            else -> "Live · updated ${ageText(chosenVehicle.observedAt, nowMs)} ago"
                        }
                        val statusColor = when {
                            isDemo -> MaterialTheme.colorScheme.onSurfaceVariant
                            journey == null && activeFocus == null && chosenVehicle == null -> when {
                                snapshotFetchedAt != null && snapshotFresh && vehicleError == null -> Color(0xFF1E9E5A)
                                snapshotFetchedAt != null -> Color(0xFFD97706)
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                            chosenVehicle != null && fresh -> Color(0xFF1E9E5A)
                            chosenVehicle != null && !fresh -> Color(0xFFD97706)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                        Text(
                            statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        chosenVehicle?.occupancy?.takeIf { it.isNotBlank() && journey != null }?.let { occ ->
                            OccupancyBars(occ)
                        }
                    }
                }
                if (journey != null) {
                    Text(
                        "Timetable",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onTimetable)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
            }

            if (unavailableNotice != null) {
                Text(
                    unavailableNotice,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB45309),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFFD97706).copy(alpha = 0.12f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (journey != null) {
                val trackedNote = listOfNotNull(
                    serviceRefreshError?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
                    enrichmentError?.let(::sanitizeRiderText)?.takeIf(String::isNotBlank),
                ).joinToString(" · ")
                if (trackedNote.isNotEmpty()) {
                    Text(
                        trackedNote,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFB45309),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFFD97706).copy(alpha = 0.12f))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterPill("Street", !networkDiagram) { networkDiagram = false }
                    FilterPill(if (journey != null) "Route" else "Diagram", networkDiagram) { networkDiagram = true }
                }
                if (journey == null) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item { FilterPill("All", filter == null) { onFilterChange(null) } }
                        item { FilterPill("Trains", filter == VehicleMode.TRAIN) { onFilterChange(VehicleMode.TRAIN) } }
                        item { FilterPill("Metro", filter == VehicleMode.METRO) { onFilterChange(VehicleMode.METRO) } }
                        item { FilterPill("Light rail", filter == VehicleMode.LIGHT_RAIL) { onFilterChange(VehicleMode.LIGHT_RAIL) } }
                        item { FilterPill("Ferries", filter == VehicleMode.FERRY) { onFilterChange(VehicleMode.FERRY) } }
                        item { FilterPill("Buses", filter == VehicleMode.BUS) { onFilterChange(VehicleMode.BUS) } }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Stop tracking",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                            .clickable(onClick = onStopTracking)
                            .semantics { contentDescription = "Stop tracking and browse all vehicles" }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            Box(Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp)) {
                if (networkDiagram && journey != null) {
                    JourneyCorridorDiagram(
                        journey = journey,
                        vehicle = chosenVehicle,
                        matchedStopIndex = matchedStopIndex,
                        reportedStopIndex = reportedStopIndex,
                        isDark = isDark,
                        modifier = Modifier.fillMaxSize(),
                        fresh = fresh || isDemo,
                        segmentFraction = liveSegmentFraction,
                    )
                } else if (networkDiagram) {
                    SydneyNetworkDiagram(
                        vehicles = diagramVehicles,
                        isDark = isDark,
                        trackedJourney = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    GeographicMap(
                        calls = routeCalls,
                        path = journey?.path.orEmpty(),
                        vehicles = mapVehicles,
                        selected = chosenVehicle,
                        focusedVehicle = activeFocus,
                        nearbyStops = nearbyStops,
                        currentStation = currentStation,
                        activeViewport = activeViewport,
                        defaultMode = defaultMode,
                        activeIndex = matchedStopIndex,
                        animate = animate && (fresh || isDemo),
                        isDark = isDark,
                        onVehicleSelect = onVehicleSelect,
                        onCameraIdle = { minLat, maxLat, minLon, maxLon, zoom ->
                            if (minLat.isFinite() && maxLat.isFinite() && minLon.isFinite() && maxLon.isFinite() && zoom.isFinite() &&
                                minLat < maxLat && minLon < maxLon &&
                                minLat >= -90.0 && maxLat <= 90.0 && minLon >= -180.0 && maxLon <= 180.0
                            ) {
                                localViewport = MapViewport(minLat, maxLat, minLon, maxLon, zoom)
                            }
                            onCameraIdle(minLat, maxLat, minLon, maxLon, zoom)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (journey == null) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val shownCount = if (networkDiagram) diagramVehicles.size else mapVehicles.size
                    val label = when {
                        networkDiagram -> if (shownCount == 1) "train or metro" else "trains & metros"
                        filter == VehicleMode.TRAIN -> if (shownCount == 1) "train" else "trains"
                        filter == VehicleMode.METRO -> if (shownCount == 1) "metro" else "metro trains"
                        filter == VehicleMode.LIGHT_RAIL -> if (shownCount == 1) "light rail" else "light rail trams"
                        filter == VehicleMode.FERRY -> if (shownCount == 1) "ferry" else "ferries"
                        filter == VehicleMode.BUS -> if (shownCount == 1) "bus" else "buses"
                        else -> if (shownCount == 1) "vehicle" else "vehicles"
                    }
                    Text(
                        if (!networkDiagram && mapVehicles.isEmpty() && listVehicles.isNotEmpty()) "${visibleVehicles.size} live across Sydney"
                        else "$shownCount $label shown",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (!networkDiagram && visibleVehicles.size > mapVehicles.size) {
                        Text(
                            if (activeViewport == null) "Sydney area" else "In map area",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (shownCount > 0) {
                        Text(
                            "Updates every 15s",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (journey == null && activeFocus != null) {
            FocusedVehicleCard(
                vehicle = activeFocus,
                nowMs = nowMs,
                onClearFocus = onClearFocus,
            )
        } else if (journey == null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Live services",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "Tap a vehicle to isolate",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (listVehicles.isEmpty() && vehicleError != null) {
                val safeError = sanitizeRiderText(vehicleError).ifBlank {
                    "Live vehicle positions could not be loaded right now."
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.75f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "Live vehicles unavailable",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            safeError,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Button(
                            onClick = onRetryVehicles,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text("Retry", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            } else if (listVehicles.isEmpty()) {
                val emptyTitle = when (filter) {
                    VehicleMode.TRAIN -> "No live trains in this map area"
                    VehicleMode.BUS -> "No live buses in this map area"
                    VehicleMode.METRO -> "No live metro services in this map area"
                    VehicleMode.LIGHT_RAIL -> "No live light rail services in this map area"
                    VehicleMode.FERRY -> "No live ferries in this map area"
                    null -> "No live vehicles in this map area"
                }
                val emptyHint = when (filter) {
                    VehicleMode.TRAIN -> "Pan out or switch to All / Buses to see nearby services"
                    VehicleMode.BUS -> "Pan out or switch to All / Trains to see nearby services"
                    VehicleMode.FERRY -> "Sydney Ferries operate on Sydney Harbour & Parramatta River"
                    VehicleMode.LIGHT_RAIL -> "Light Rail operates in CBD, Inner West, Randwick & Parramatta"
                    VehicleMode.METRO -> "Sydney Metro operates from Tallawong through CBD to Bankstown"
                    else -> "Pan out or switch transport filters to see nearby services"
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.75f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            emptyTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            emptyHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.75f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                ) {
                    itemsIndexed(listVehicles.take(12), key = { idx, v -> "${v.source}:${v.id}:$idx" }) { idx, v ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { onVehicleSelect(v) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ModeBadge(v.route ?: if (v.mode == VehicleMode.BUS) "Bus" else "Train", v.mode.name)
                            Column(Modifier.weight(1f)) {
                                val cleanLoc = cleanVehicleLocation(v, emptyList())
                                val cleanRoute = v.route?.let(::sanitizeRiderText)?.takeIf { it.isNotBlank() }
                                val rowTitle = if (cleanLoc == "En route" && cleanRoute != null) {
                                    when (v.mode) {
                                        VehicleMode.BUS -> "Route $cleanRoute"
                                        VehicleMode.FERRY -> "Ferry $cleanRoute"
                                        VehicleMode.METRO -> "Metro $cleanRoute"
                                        VehicleMode.LIGHT_RAIL -> "Light Rail $cleanRoute"
                                        VehicleMode.TRAIN -> "$cleanRoute Service"
                                    }
                                } else cleanLoc
                                Text(
                                    rowTitle,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${when (v.mode) {
                                        VehicleMode.BUS -> "Sydney Buses"
                                        VehicleMode.METRO -> "Sydney Metro"
                                        VehicleMode.LIGHT_RAIL -> "Light Rail"
                                        VehicleMode.FERRY -> "Sydney Ferries"
                                        VehicleMode.TRAIN -> "Sydney Trains"
                                    }} · ${ageText(v.observedAt, nowMs)} ago",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            v.occupancy?.takeIf { it.isNotBlank() }?.let { OccupancyBars(it) }
                        }
                        if (idx < kotlin.math.min(11, listVehicles.lastIndex)) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                        }
                    }
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (routeCalls.isNotEmpty()) "Stops (${routeCalls.size})" else "Stops",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    val progressText = when {
                        routeCalls.isEmpty() -> "No stop list available for this departure"
                        matchedStopIndex != null && reportedStopIndex == null -> {
                            val a = cleanRiderLabel(routeCalls[matchedStopIndex].stop.name.substringBefore(','), "Stop")
                            val b = routeCalls.getOrNull(matchedStopIndex + 1)?.stop?.name?.substringBefore(',')
                                ?.let { cleanRiderLabel(it, a) } ?: a
                            "Between $a and $b"
                        }
                        matchedStopIndex != null -> "${matchedStopIndex + 1} of ${routeCalls.size} · last reported stop"
                        else -> null
                    }
                    if (progressText != null) {
                        Text(
                            progressText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            StopTimeline(
                calls = routeCalls,
                defaultMode = journey.mode.name,
                currentIndex = matchedStopIndex,
                animate = animate && (fresh || isDemo),
                estimated = reportedStopIndex == null && estimatedSegment != null,
                modifier = Modifier.fillMaxWidth().weight(1f),
                isDark = isDark,
                vehicle = if (fresh || isDemo) chosenVehicle else null,
            )
        }
    }
}

@Composable
private fun FocusedVehicleCard(
    vehicle: Vehicle,
    nowMs: Long,
    onClearFocus: () -> Unit,
) {
    val fresh = isVehicleFresh(vehicle.observedAt, nowMs)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ModeBadge(vehicle.route ?: if (vehicle.mode == VehicleMode.BUS) "Bus" else "Train", vehicle.mode.name)
            Column(Modifier.weight(1f)) {
                Text(
                    cleanVehicleLocation(vehicle, emptyList()),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    if (fresh) "Live · updated ${ageText(vehicle.observedAt, nowMs)} ago"
                    else "Last seen ${ageText(vehicle.observedAt, nowMs)} ago",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (fresh) Color(0xFF1E9E5A) else Color(0xFFD97706),
                )
            }
            vehicle.occupancy?.takeIf { it.isNotBlank() }?.let { OccupancyBars(it) }
        }
        OutlinedButton(
            onClick = onClearFocus,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Show all vehicles", fontWeight = FontWeight.SemiBold)
        }
    }
}

internal fun cleanVehicleLocation(vehicle: Vehicle?, calls: List<Call>): String {
    if (vehicle == null) return "Live map"
    vehicle.stopId?.let { id ->
        val matched = calls.firstOrNull { it.stop.id == id }?.stop?.name?.substringBefore(',')
        if (!matched.isNullOrBlank() && !isRawTfnswToken(matched)) return "Near $matched"
    }
    vehicle.locationLabel?.let { rawLabel ->
        val cleanLabel = sanitizeRiderText(rawLabel)
        if (cleanLabel.isNotBlank()) return cleanLabel
    }
    vehicle.stopId?.let { id ->
        val raw = id.trim()
        if (!raw.startsWith(".")) {
            if (raw.contains('.')) {
                val prefix = raw.substringBefore('.').trim()
                if (prefix.isNotBlank() && !isRawTfnswToken(prefix)) {
                    val cleanedPrefix = when (prefix.lowercase()) {
                        "mountains" -> "Blue Mountains"
                        "metronet" -> "Metro network"
                        "southcoast" -> "South Coast"
                        "illawarra" -> "Illawarra"
                        "northcoast" -> "North Coast"
                        else -> sanitizeRiderText(prefix.replace(Regex("([a-z])([A-Z])"), "$1 $2"))
                    }
                    if (cleanedPrefix.isNotBlank() && cleanedPrefix.any(Char::isLetter)) {
                        return if (cleanedPrefix.contains("Mountains") || cleanedPrefix.contains("network") || cleanedPrefix.contains("Coast")) {
                            cleanedPrefix
                        } else {
                            "Near $cleanedPrefix"
                        }
                    }
                }
            } else if (!isRawTfnswToken(raw)) {
                val stripped = raw.replace(RAW_CODE_REGEX, "").trim()
                if (stripped.isNotBlank() &&
                    !isRawTfnswToken(stripped) &&
                    stripped.any(Char::isLetter) &&
                    !stripped.all { it.isDigit() || it == '-' || it == '_' }
                ) {
                    return "Near ${stripped.substringBefore(',').replace(Regex("([a-z])([A-Z])"), "$1 $2")}"
                }
            }
        }
    }
    return when {
        vehicle.lat < -34.05 -> "South Coast / Southern Sydney"
        vehicle.lon < 150.72 -> "Blue Mountains / Outer West"
        vehicle.lat > -33.65 -> "Northern Sydney / Central Coast"
        else -> "En route"
    }
}

internal fun parseStopEpoch(raw: String?): Long? {
    if (raw.isNullOrBlank()) return null
    return runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(raw).toEpochMilli() }
        .getOrNull()
}

internal fun computeSegmentFraction(
    calls: List<Call>,
    segmentIndex: Int,
    vehicle: Vehicle?,
    nowMs: Long = System.currentTimeMillis(),
): Float? {
    if (segmentIndex !in 0 until calls.lastIndex) return null
    val a = calls[segmentIndex]
    val b = calls[segmentIndex + 1]

    val gpsFraction: Float? = if (
        vehicle != null &&
        a.stop.lat != null && a.stop.lon != null &&
        b.stop.lat != null && b.stop.lon != null
    ) {
        val latScale = 111_320.0
        val lonScale = latScale * cos(Math.toRadians(vehicle.lat))
        val ax = (a.stop.lon - vehicle.lon) * lonScale
        val ay = (a.stop.lat - vehicle.lat) * latScale
        val dx = (b.stop.lon - a.stop.lon) * lonScale
        val dy = (b.stop.lat - a.stop.lat) * latScale
        val lenSq = dx * dx + dy * dy
        if (lenSq >= 100.0) {
            val proj = (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0)
            val dist = kotlin.math.hypot(ax + proj * dx, ay + proj * dy)
            if (dist <= 400.0) proj.toFloat() else null
        } else null
    } else null

    val depMs = parseStopEpoch(a.time)
    val arrMs = parseStopEpoch(b.time)
    val timeFraction: Float? = if (depMs != null && arrMs != null && arrMs > depMs) {
        when {
            nowMs <= depMs -> 0f
            nowMs >= arrMs -> 1f
            else -> ((nowMs - depMs).toDouble() / (arrMs - depMs).toDouble()).toFloat().coerceIn(0f, 1f)
        }
    } else null

    return when {
        gpsFraction != null && timeFraction != null -> {
            if (gpsFraction in 0.03f..0.97f) gpsFraction else timeFraction
        }
        gpsFraction != null -> gpsFraction
        timeFraction != null -> timeFraction
        else -> null
    }
}

internal data class TrackSnap(
    val lat: Double,
    val lon: Double,
    val vertexIndex: Int,
    val bearingDeg: Double,
)

internal fun bearingBetweenDegrees(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val dLon = Math.toRadians(bLon - aLon)
    val lat1 = Math.toRadians(aLat)
    val lat2 = Math.toRadians(bLat)
    val y = sin(dLon) * cos(lat2)
    val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
    return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
}

private fun nearestTrackVertex(points: List<Pair<Double, Double>>, lat: Double, lon: Double): Pair<Int, Double> {
    var bestIdx = 0
    var bestDist = Double.MAX_VALUE
    points.forEachIndexed { idx, (pLat, pLon) ->
        val d = distanceMeters(lat, lon, pLat, pLon)
        if (d < bestDist) {
            bestDist = d
            bestIdx = idx
        }
    }
    return bestIdx to bestDist
}

internal fun snapToTrack(
    trackPoints: List<Pair<Double, Double>>,
    lat: Double,
    lon: Double,
    maxSnapMeters: Double = 250.0,
): TrackSnap? {
    if (trackPoints.size < 2) return null
    val latScale = 111_320.0
    val lonScale = latScale * cos(Math.toRadians(lat))
    var bestDist = Double.MAX_VALUE
    var bestLat = lat
    var bestLon = lon
    var bestIdx = 0
    var bestBearing = 0.0

    for (i in 0 until trackPoints.lastIndex) {
        val (aLat, aLon) = trackPoints[i]
        val (bLat, bLon) = trackPoints[i + 1]
        val ax = (aLon - lon) * lonScale
        val ay = (aLat - lat) * latScale
        val dx = (bLon - aLon) * lonScale
        val dy = (bLat - aLat) * latScale
        val lenSq = dx * dx + dy * dy
        val t = if (lenSq > 0.01) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
        val dist = kotlin.math.hypot(ax + t * dx, ay + t * dy)
        if (dist < bestDist) {
            bestDist = dist
            bestLat = aLat + (bLat - aLat) * t
            bestLon = aLon + (bLon - aLon) * t
            bestIdx = i
            bestBearing = bearingBetweenDegrees(aLat, aLon, bLat, bLon)
        }
    }
    if (bestDist > maxSnapMeters) return null
    return TrackSnap(lat = bestLat, lon = bestLon, vertexIndex = bestIdx, bearingDeg = bestBearing)
}

internal fun sliceTrackSegment(
    trackPoints: List<Pair<Double, Double>>,
    aLat: Double,
    aLon: Double,
    bLat: Double,
    bLon: Double,
): List<Pair<Double, Double>> {
    if (trackPoints.size < 2) return listOf(aLat to aLon, bLat to bLon)
    val (idxA, distA) = nearestTrackVertex(trackPoints, aLat, aLon)
    val (idxB, distB) = nearestTrackVertex(trackPoints, bLat, bLon)
    if (distA > 600.0 || distB > 600.0 || idxA == idxB) {
        return listOf(aLat to aLon, bLat to bLon)
    }
    val sub = if (idxA < idxB) {
        trackPoints.subList(idxA, idxB + 1)
    } else {
        trackPoints.subList(idxB, idxA + 1).reversed()
    }
    return buildList(sub.size + 2) {
        if (distanceMeters(aLat, aLon, sub.first().first, sub.first().second) > 20.0) add(aLat to aLon)
        addAll(sub)
        if (distanceMeters(bLat, bLon, sub.last().first, sub.last().second) > 20.0) add(bLat to bLon)
    }
}

internal fun interpolateAlongTrack(
    trackPoints: List<Pair<Double, Double>>,
    fromLat: Double,
    fromLon: Double,
    toLat: Double,
    toLon: Double,
    progress: Float,
): TrackSnap {
    val t = progress.coerceIn(0f, 1f).toDouble()
    val path = sliceTrackSegment(trackPoints, fromLat, fromLon, toLat, toLon)
    if (path.size < 2) {
        val lat = fromLat + (toLat - fromLat) * t
        val lon = fromLon + (toLon - fromLon) * t
        return TrackSnap(lat, lon, 0, bearingBetweenDegrees(fromLat, fromLon, toLat, toLon))
    }
    val segLengths = DoubleArray(path.lastIndex) { i ->
        distanceMeters(path[i].first, path[i].second, path[i + 1].first, path[i + 1].second)
    }
    val total = segLengths.sum()
    if (total <= 1.0) {
        return TrackSnap(path.last().first, path.last().second, path.lastIndex, bearingBetweenDegrees(fromLat, fromLon, toLat, toLon))
    }
    val targetDist = total * t
    var acc = 0.0
    for (i in segLengths.indices) {
        val len = segLengths[i]
        if (acc + len >= targetDist || i == segLengths.lastIndex) {
            val localT = if (len > 0.01) ((targetDist - acc) / len).coerceIn(0.0, 1.0) else 0.0
            val a = path[i]
            val b = path[i + 1]
            return TrackSnap(
                lat = a.first + (b.first - a.first) * localT,
                lon = a.second + (b.second - a.second) * localT,
                vertexIndex = i,
                bearingDeg = bearingBetweenDegrees(a.first, a.second, b.first, b.second),
            )
        }
        acc += len
    }
    return TrackSnap(toLat, toLon, path.lastIndex, bearingBetweenDegrees(fromLat, fromLon, toLat, toLon))
}

internal fun estimateSegment(calls: List<Call>, vehicle: Vehicle): Int? {
    val latScale = 111_320.0
    val lonScale = latScale * kotlin.math.cos(Math.toRadians(vehicle.lat))
    val candidates = calls.zipWithNext().mapIndexedNotNull { index, (first, second) ->
        val aLat = first.stop.lat ?: return@mapIndexedNotNull null
        val aLon = first.stop.lon ?: return@mapIndexedNotNull null
        val bLat = second.stop.lat ?: return@mapIndexedNotNull null
        val bLon = second.stop.lon ?: return@mapIndexedNotNull null
        val ax = (aLon - vehicle.lon) * lonScale
        val ay = (aLat - vehicle.lat) * latScale
        val dx = (bLon - aLon) * lonScale
        val dy = (bLat - aLat) * latScale
        val length = dx * dx + dy * dy
        if (length < 100.0) return@mapIndexedNotNull null
        val projection = (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
        val distance = kotlin.math.hypot(ax + projection * dx, ay + projection * dy)
        index to distance
    }.sortedBy { it.second }
    val best = candidates.firstOrNull() ?: return null
    if (best.second > 250.0) return null
    if (candidates.drop(1).any { abs(it.first - best.first) > 1 && it.second < best.second + 75.0 }) return null
    return best.first
}

@Composable
private fun GeographicMap(
    calls: List<Call>,
    path: List<Pair<Double, Double>> = emptyList(),
    vehicles: List<Vehicle>,
    selected: Vehicle?,
    focusedVehicle: Vehicle?,
    nearbyStops: List<Stop>,
    currentStation: Stop?,
    activeViewport: MapViewport?,
    defaultMode: String,
    activeIndex: Int?,
    animate: Boolean,
    isDark: Boolean,
    onVehicleSelect: (Vehicle) -> Unit,
    onCameraIdle: (Double, Double, Double, Double, Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val density = resources.displayMetrics.density
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    val vehicleIcons = remember(mapView, density) {
        val factory = IconFactory.getInstance(context)
        VehicleMode.entries.associateWith { mode ->
            factory.fromBitmap(vehiclePin(mode, density))
        }
    }
    val directionalIcons = remember(mapView, density) {
        mutableMapOf<Pair<VehicleMode, Int>, org.maplibre.android.annotations.Icon>()
    }
    fun iconForDirectional(mode: VehicleMode, bearingDeg: Double): org.maplibre.android.annotations.Icon {
        val bucket = (((bearingDeg / 15.0).let { kotlin.math.round(it).toInt() }) * 15) % 360
        val normalized = if (bucket < 0) bucket + 360 else bucket
        return directionalIcons.getOrPut(mode to normalized) {
            IconFactory.getInstance(context).fromBitmap(directionalVehiclePin(mode, normalized.toFloat(), density))
        }
    }
    val stopIcons = remember(mapView, density) {
        val factory = IconFactory.getInstance(context)
        VehicleMode.entries.associateWith { mode ->
            factory.fromBitmap(stopPin(mode, isCurrent = false, density = density))
        }
    }
    val currentStopIcons = remember(mapView, density) {
        val factory = IconFactory.getInstance(context)
        VehicleMode.entries.associateWith { mode ->
            factory.fromBitmap(stopPin(mode, isCurrent = true, density = density))
        }
    }
    val styleUrl = if (isDark) MAP_STYLE_DARK else MAP_STYLE_LIGHT
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleReady by remember { mutableStateOf(false) }
    var appliedStyleUrl by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableStateOf(true) }
    var markers by remember { mutableStateOf<Map<Long, Vehicle>>(emptyMap()) }
    val routePolylines = remember { mutableListOf<Polyline>() }
    val stopMarkers = remember { mutableListOf<Marker>() }
    val vehicleMarkersByKey = remember { mutableMapOf<String, Pair<Marker, Vehicle>>() }
    var previousReport by remember { mutableStateOf<Vehicle?>(null) }
    var lastRouteSignature by remember { mutableStateOf<RouteRenderSignature?>(null) }
    var lastVehiclesSignature by remember { mutableStateOf<List<String>?>(null) }
    var centeredOverviewKey by remember { mutableStateOf<String?>(null) }
    var restoredViewportOnce by remember { mutableStateOf(false) }
    var wasFocused by remember { mutableStateOf(focusedVehicle != null) }

    val trackedKey = remember(calls) {
        if (calls.size >= 2) "${calls.firstOrNull()?.stop?.id}:${calls.lastOrNull()?.stop?.id}:${calls.size}" else ""
    }
    var userPannedFocused by remember(focusedVehicle?.id, focusedVehicle?.source) { mutableStateOf(false) }
    var userPannedTracked by remember(trackedKey) { mutableStateOf(false) }
    var fittedKey by remember { mutableStateOf<String?>(null) }
    var fittedWithVehicleForKey by remember { mutableStateOf<String?>(null) }
    var recentreNonce by remember { mutableIntStateOf(0) }

    val latestOnCameraIdle by rememberUpdatedState(onCameraIdle)
    val latestStyleReady by rememberUpdatedState(styleReady)
    val latestOnVehicleSelect by rememberUpdatedState(onVehicleSelect)
    val latestFocusedVehicle by rememberUpdatedState(focusedVehicle)
    val latestCallsSize by rememberUpdatedState(calls.size)

    DisposableEffect(mapView, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(map, styleUrl) {
        val ready = map ?: return@LaunchedEffect
        if (appliedStyleUrl != styleUrl) {
            styleReady = false
            waiting = true
            routePolylines.clear()
            stopMarkers.clear()
            vehicleMarkersByKey.clear()
            markers = emptyMap()
            lastRouteSignature = null
            lastVehiclesSignature = null
            appliedStyleUrl = styleUrl
            ready.setStyle(styleUrl) { styleReady = true }
        }
    }

    LaunchedEffect(styleReady) {
        if (!styleReady) {
            delay(7_000)
            waiting = false
        }
    }

    LaunchedEffect(trackedKey) {
        if (trackedKey.isEmpty()) {
            fittedKey = null
            fittedWithVehicleForKey = null
        } else if (fittedKey != trackedKey) {
            fittedWithVehicleForKey = null
        }
    }

    LaunchedEffect(
        trackedKey,
        focusedVehicle?.id,
        focusedVehicle?.source,
        focusedVehicle?.lat,
        focusedVehicle?.lon,
        userPannedFocused,
        userPannedTracked,
        recentreNonce,
        vehicles.size,
        currentStation?.id,
        styleReady,
    ) {
        val ready = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect
        if (focusedVehicle != null && calls.isEmpty()) {
            wasFocused = true
            centeredOverviewKey = null
            if (!userPannedFocused) {
                val targetZoom = max(ready.cameraPosition.zoom, 13.5)
                val camPos = CameraPosition.Builder()
                    .target(LatLng(focusedVehicle.lat, focusedVehicle.lon))
                    .zoom(targetZoom)
                    .bearing(0.0)
                    .tilt(0.0)
                    .build()
                ready.animateCamera(CameraUpdateFactory.newCameraPosition(camPos), 450)
            }
            return@LaunchedEffect
        }
        val returningFromFocus = wasFocused && focusedVehicle == null
        if (focusedVehicle == null) {
            wasFocused = false
        }
        val stopPoints = validStopPointsWithCalls(calls)
        if (stopPoints.size >= 2) {
            centeredOverviewKey = null
            val validVehicles = vehicles.filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
            val hasVehicles = validVehicles.isNotEmpty()
            val needsInitialFit = fittedKey != trackedKey
            val needsVehicleRefit = hasVehicles && fittedWithVehicleForKey != trackedKey
            if (!userPannedTracked && (needsInitialFit || needsVehicleRefit)) {
                val points = stopPoints.map { LatLng(it.lat, it.lon) } + validVehicles.map { LatLng(it.lat, it.lon) }
                val bounds = LatLngBounds.Builder().includes(points).build()
                val northReset = CameraPosition.Builder(ready.cameraPosition)
                    .bearing(0.0)
                    .tilt(0.0)
                    .build()
                ready.moveCamera(CameraUpdateFactory.newCameraPosition(northReset))
                runCatching { ready.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, 120, 64, 64, 140)) }
                fittedKey = trackedKey
                if (hasVehicles) {
                    fittedWithVehicleForKey = trackedKey
                }
            }
            return@LaunchedEffect
        }
        val overviewKey = currentStation?.id ?: "sydney"
        if (returningFromFocus && activeViewport != null) {
            restoredViewportOnce = true
            centeredOverviewKey = overviewKey
            val camPos = CameraPosition.Builder()
                .target(LatLng(activeViewport.centerLat, activeViewport.centerLon))
                .zoom(activeViewport.zoom)
                .bearing(0.0)
                .tilt(0.0)
                .build()
            ready.moveCamera(CameraUpdateFactory.newCameraPosition(camPos))
        } else if (!restoredViewportOnce && activeViewport != null) {
            restoredViewportOnce = true
            centeredOverviewKey = overviewKey
            val camPos = CameraPosition.Builder()
                .target(LatLng(activeViewport.centerLat, activeViewport.centerLon))
                .zoom(activeViewport.zoom)
                .bearing(0.0)
                .tilt(0.0)
                .build()
            ready.moveCamera(CameraUpdateFactory.newCameraPosition(camPos))
        } else if (centeredOverviewKey != overviewKey && activeViewport == null) {
            restoredViewportOnce = true
            centeredOverviewKey = overviewKey
            val anchor = currentStation?.takeIf { it.lat != null && it.lon != null }
                ?: nearbyStops.firstOrNull { it.lat != null && it.lon != null }
            val target = if (anchor != null) LatLng(anchor.lat!!, anchor.lon!!) else LatLng(-33.8688, 151.2093)
            val zoom = if (anchor != null) 12.6 else 11.5
            val camPos = CameraPosition.Builder()
                .target(target)
                .zoom(zoom)
                .bearing(0.0)
                .tilt(0.0)
                .build()
            ready.moveCamera(CameraUpdateFactory.newCameraPosition(camPos))
        }
    }

    Box(modifier.clip(RoundedCornerShape(12.dp))) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                mapView.apply {
                    getMapAsync { ready ->
                        ready.uiSettings.isLogoEnabled = false
                        ready.uiSettings.isCompassEnabled = true
                        ready.uiSettings.isRotateGesturesEnabled = false
                        ready.uiSettings.isTiltGesturesEnabled = false
                        ready.addOnCameraMoveStartedListener { reason ->
                            if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                                if (latestFocusedVehicle != null) {
                                    userPannedFocused = true
                                }
                                if (latestCallsSize >= 2) {
                                    userPannedTracked = true
                                }
                            }
                        }
                        ready.addOnCameraIdleListener {
                            if (!latestStyleReady) return@addOnCameraIdleListener
                            val bounds = ready.projection.visibleRegion.latLngBounds
                            val zoom = ready.cameraPosition.zoom
                            latestOnCameraIdle(
                                bounds.latitudeSouth,
                                bounds.latitudeNorth,
                                bounds.longitudeWest,
                                bounds.longitudeEast,
                                zoom,
                            )
                        }
                        ready.setOnMarkerClickListener { marker ->
                            val vehicle = markers[marker.id]
                            if (vehicle != null) {
                                latestOnVehicleSelect(vehicle)
                                true
                            } else {
                                false
                            }
                        }
                        map = ready
                        appliedStyleUrl = styleUrl
                        ready.setStyle(styleUrl) { styleReady = true }
                    }
                }
            },
        )
        if (!styleReady) {
            RouteMapCanvas(
                calls, vehicles, selected, activeIndex, animate && !waiting, onVehicleSelect,
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow),
            )
            Text(
                if (waiting) "Loading map…" else "Map unavailable · route diagram",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp),
            )
        }
        val showRecentre = (focusedVehicle != null && userPannedFocused) || (calls.size >= 2 && userPannedTracked) || calls.size >= 2
        if (showRecentre && styleReady) {
            Surface(
                onClick = {
                    if (focusedVehicle != null && calls.isEmpty()) {
                        userPannedFocused = false
                    } else {
                        userPannedTracked = false
                        fittedKey = null
                        fittedWithVehicleForKey = null
                    }
                    recentreNonce += 1
                },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                shadowElevation = 2.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
            ) {
                Text(
                    "Recentre",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }

    val overviewStops = remember(calls, nearbyStops, currentStation) {
        if (calls.isNotEmpty()) {
            emptyList()
        } else {
            val combined = buildList {
                currentStation?.let { add(it to true) }
                nearbyStops.forEach { stop ->
                    if (stop.id != currentStation?.id) add(stop to false)
                }
            }
            combined.filter { (stop, _) ->
                val lat = stop.lat
                val lon = stop.lon
                lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0
            }.distinctBy { it.first.id }
        }
    }

    LaunchedEffect(map, styleReady, calls, path, vehicles, overviewStops, activeIndex, animate, isDark, defaultMode) {
        val ready = map ?: return@LaunchedEffect
        if (!styleReady) return@LaunchedEffect

        val routeSignature = RouteRenderSignature(
            callsKey = calls.map { "${it.stop.id}:${it.line}:${it.mode}" },
            pathSize = path.size,
            activeIndex = activeIndex,
            animate = animate,
            isDark = isDark,
            stopsKey = overviewStops.map { (stop, isCurrent) -> "${stop.id}:${stop.lat}:${stop.lon}:${stop.mode}:$isCurrent" },
            defaultMode = defaultMode,
        )
        if (routeSignature != lastRouteSignature) {
            lastRouteSignature = routeSignature
            routePolylines.forEach { runCatching { ready.removePolyline(it) } }
            routePolylines.clear()
            stopMarkers.forEach { runCatching { ready.removeMarker(it) } }
            stopMarkers.clear()

            val stopPoints = validStopPointsWithCalls(calls)
            val stopsLatLng = stopPoints.map { LatLng(it.lat, it.lon) }
            val trackPairs = path.mapNotNull { (lat, lon) ->
                if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
            }
            val trackPoints = trackPairs.map { LatLng(it.first, it.second) }
            val polylinePoints = if (trackPoints.size >= 2) trackPoints else stopsLatLng
            if (polylinePoints.size >= 2) {
                val firstCall = calls.firstOrNull()
                val routeMode = firstCall?.mode?.name?.lowercase() ?: defaultMode
                val routeColor = resolveRouteLineColor(
                    line = firstCall?.line,
                    mode = routeMode,
                    isDark = isDark,
                    fallback = Color(0xFF345587),
                ).toArgbCompat()

                // Draw per-leg curved track colors when a journey has line changes (no straight-line triangles)
                val distinctLegRuns = mutableListOf<Triple<IndexedStopPoint, IndexedStopPoint, Int>>()
                if (stopPoints.size >= 2) {
                    var runStart = stopPoints.first()
                    var runColor = resolveRouteLineColor(
                        line = runStart.call.line,
                        mode = runStart.call.mode?.name?.lowercase() ?: routeMode,
                        isDark = isDark,
                        fallback = Color(0xFF345587),
                    ).toArgbCompat()
                    for (i in 1 until stopPoints.size) {
                        val sp = stopPoints[i]
                        val spColor = resolveRouteLineColor(
                            line = sp.call.line,
                            mode = sp.call.mode?.name?.lowercase() ?: routeMode,
                            isDark = isDark,
                            fallback = Color(0xFF345587),
                        ).toArgbCompat()
                        if (spColor != runColor) {
                            distinctLegRuns += Triple(runStart, sp, runColor)
                            runStart = sp
                            runColor = spColor
                        }
                    }
                    distinctLegRuns += Triple(runStart, stopPoints.last(), runColor)
                }

                if (distinctLegRuns.size > 1 && trackPairs.size >= 2) {
                    distinctLegRuns.forEach { (startPt, endPt, legColor) ->
                        val legLatLng = sliceTrackSegment(trackPairs, startPt.lat, startPt.lon, endPt.lat, endPt.lon)
                            .map { LatLng(it.first, it.second) }
                        if (legLatLng.size >= 2) {
                            routePolylines += ready.addPolyline(PolylineOptions().addAll(legLatLng).color(legColor).width(4f))
                        }
                    }
                } else {
                    routePolylines += ready.addPolyline(PolylineOptions().addAll(polylinePoints).color(routeColor).width(4f))
                }

                // Highlight the active segment using the ACTUAL curved rail geometry (never a straight chord triangle!)
                if (animate && activeIndex != null) {
                    val activePos = stopPoints.indexOfFirst { it.originalIndex == activeIndex }
                    if (activePos in 0 until stopPoints.lastIndex) {
                        val activePoint = stopPoints[activePos]
                        val nextPoint = stopPoints[activePos + 1]
                        val segColor = resolveRouteLineColor(
                            line = activePoint.call.line,
                            mode = activePoint.call.mode?.name?.lowercase() ?: routeMode,
                            isDark = isDark,
                            fallback = Color(0xFFF37021),
                        ).toArgbCompat()
                        val curvedActive = sliceTrackSegment(trackPairs, activePoint.lat, activePoint.lon, nextPoint.lat, nextPoint.lon)
                            .map { LatLng(it.first, it.second) }
                        if (curvedActive.size >= 2) {
                            routePolylines += ready.addPolyline(
                                PolylineOptions()
                                    .addAll(curvedActive)
                                    .color(segColor)
                                    .width(5.5f),
                            )
                        }
                    }
                }
                val factory = IconFactory.getInstance(context)
                val normalDot = factory.fromBitmap(stopDotBitmap(routeColor, false, density))
                val activeDot = factory.fromBitmap(stopDotBitmap(routeColor, true, density))
                stopPoints.forEach { stopPoint ->
                    val call = stopPoint.call
                    val callMode = call.mode?.name?.lowercase() ?: routeMode
                    val dotColor = resolveRouteLineColor(
                        line = call.line,
                        mode = callMode,
                        isDark = isDark,
                        fallback = Color(0xFF345587),
                    ).toArgbCompat()
                    val emphasize = stopPoint.originalIndex == 0 ||
                        stopPoint.originalIndex == calls.lastIndex ||
                        stopPoint.originalIndex == activeIndex
                    val dotIcon = if (dotColor == routeColor) {
                        if (emphasize) activeDot else normalDot
                    } else {
                        factory.fromBitmap(stopDotBitmap(dotColor, emphasize, density))
                    }
                    val cleanTitle = sanitizeRiderText(call.stop.name.substringBefore(',')).ifBlank { "Stop" }
                    stopMarkers += ready.addMarker(
                        MarkerOptions()
                            .position(LatLng(stopPoint.lat, stopPoint.lon))
                            .title(cleanTitle)
                            .snippet(modeContentDescription(call.mode ?: parseModeStringOrNull(routeMode)))
                            .icon(dotIcon),
                    )
                }
            }

            // Render distinct mode stop pins on overview map
            overviewStops.forEach { (stop, isCurrent) ->
                val lat = stop.lat ?: return@forEach
                val lon = stop.lon ?: return@forEach
                val stopMode = stopGlyphMode(stop) ?: VehicleMode.TRAIN
                val icon = if (isCurrent) currentStopIcons.getValue(stopMode) else stopIcons.getValue(stopMode)
                val cleanTitle = sanitizeRiderText(stop.name.substringBefore(',')).ifBlank { "Transit stop" }
                val snippet = buildString {
                    append(modeContentDescription(stopMode))
                    stop.distanceMeters?.let { meters ->
                        append(" · ")
                        append(if (meters < 1000) "$meters m" else String.format(java.util.Locale.ROOT, "%.1f km", meters / 1000.0))
                    }
                }
                stopMarkers += ready.addMarker(
                    MarkerOptions()
                        .position(LatLng(lat, lon))
                        .title(cleanTitle)
                        .snippet(snippet)
                        .icon(icon),
                )
            }
        }

        val vehiclesSignature = listOf("path:${path.size}") + vehicles.map { "${it.source}:${it.id}:${it.lat}:${it.lon}:${it.observedAt}:${it.mode}" }
        if (vehiclesSignature != lastVehiclesSignature) {
            lastVehiclesSignature = vehiclesSignature
            val validVehicles = vehicles.filter { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
            val desiredByKey = validVehicles.associateBy { "${it.source}:${it.id}" }

            val iterator = vehicleMarkersByKey.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in desiredByKey) {
                    runCatching { ready.removeMarker(entry.value.first) }
                    iterator.remove()
                }
            }

            val trackPairs = path.mapNotNull { (lat, lon) ->
                if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
            }
            val oldReport = previousReport
            val newReport = selected?.takeIf { calls.size > 1 && validVehicles.size == 1 }
            previousReport = newReport
            val shouldGlide = animate && oldReport != null && newReport != null &&
                oldReport.id == newReport.id && oldReport.tripId == newReport.tripId &&
                (newReport.observedAt ?: 0L) > (oldReport.observedAt ?: Long.MAX_VALUE) &&
                (oldReport.lat != newReport.lat || oldReport.lon != newReport.lon) &&
                abs(oldReport.lat - newReport.lat) < .03 && abs(oldReport.lon - newReport.lon) < .03
            var movingMarker: Marker? = null
            val targetSnap = if (calls.size > 1 && validVehicles.size == 1 && newReport != null) {
                snapToTrack(trackPairs, newReport.lat, newReport.lon, maxSnapMeters = 250.0)
            } else null

            desiredByKey.forEach { (key, vehicle) ->
                val existing = vehicleMarkersByKey[key]
                val isGlideTarget = shouldGlide && oldReport != null && vehicle == newReport
                val snappedForVehicle = if (vehicle == newReport) targetSnap else null
                val renderedLat = snappedForVehicle?.lat ?: vehicle.lat
                val renderedLon = snappedForVehicle?.lon ?: vehicle.lon
                val renderedIcon = if (snappedForVehicle != null && animate) {
                    iconForDirectional(vehicle.mode, snappedForVehicle.bearingDeg)
                } else {
                    vehicleIcons.getValue(vehicle.mode)
                }
                if (existing != null) {
                    val (marker, prevVehicle) = existing
                    marker.setIcon(renderedIcon)
                    if (isGlideTarget) {
                        movingMarker = marker
                    } else if (prevVehicle.lat != vehicle.lat || prevVehicle.lon != vehicle.lon || snappedForVehicle != null) {
                        marker.position = LatLng(renderedLat, renderedLon)
                    }
                    vehicleMarkersByKey[key] = marker to vehicle
                } else {
                    val position = if (isGlideTarget && oldReport != null) {
                        val oldSnap = snapToTrack(trackPairs, oldReport.lat, oldReport.lon, maxSnapMeters = 250.0)
                        LatLng(oldSnap?.lat ?: oldReport.lat, oldSnap?.lon ?: oldReport.lon)
                    } else {
                        LatLng(renderedLat, renderedLon)
                    }
                    val marker = ready.addMarker(
                        MarkerOptions()
                            .position(position)
                            .icon(renderedIcon),
                    )
                    if (isGlideTarget) movingMarker = marker
                    vehicleMarkersByKey[key] = marker to vehicle
                }
            }
            markers = vehicleMarkersByKey.values.associate { (marker, vehicle) -> marker.id to vehicle }

            // Uber-style smooth curved-track interpolation with heading rotation
            val from = oldReport
            val to = newReport
            if (movingMarker != null && from != null && to != null) {
                val marker = movingMarker
                val fromSnap = snapToTrack(trackPairs, from.lat, from.lon, maxSnapMeters = 250.0)
                val toSnap = targetSnap
                val startLat = fromSnap?.lat ?: from.lat
                val startLon = fromSnap?.lon ?: from.lon
                val endLat = toSnap?.lat ?: to.lat
                val endLon = toSnap?.lon ?: to.lon
                var lastBucket = -1
                animateFloatValue(0f, 1f, animationSpec = tween(1800, easing = FastOutSlowInEasing)) { progress, _ ->
                    val step = interpolateAlongTrack(trackPairs, startLat, startLon, endLat, endLon, progress)
                    marker.position = LatLng(step.lat, step.lon)
                    val bucket = (((step.bearingDeg / 15.0).let { kotlin.math.round(it).toInt() }) * 15) % 360
                    if (bucket != lastBucket) {
                        lastBucket = bucket
                        marker.setIcon(iconForDirectional(to.mode, step.bearingDeg))
                    }
                }
            }
        }
    }
}

private fun modeColorInt(mode: VehicleMode): Int = when (mode) {
    VehicleMode.TRAIN -> android.graphics.Color.rgb(243, 112, 33)
    VehicleMode.METRO -> android.graphics.Color.rgb(22, 131, 136)
    VehicleMode.LIGHT_RAIL -> android.graphics.Color.rgb(221, 30, 37)
    VehicleMode.FERRY -> android.graphics.Color.rgb(0, 119, 75)
    VehicleMode.BUS -> android.graphics.Color.rgb(0, 130, 184)
}

private fun stopDotBitmap(color: Int, emphasized: Boolean, density: Float): Bitmap {
    val dp = if (emphasized) 13f else 8f
    val size = (dp * density).toInt().coerceAtLeast(if (emphasized) 14 else 9)
    val bitmap = createBitmap(size, size)
    val canvas = android.graphics.Canvas(bitmap)
    val c = size / 2f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(c, c, c, paint)
    paint.color = color
    canvas.drawCircle(c, c, c - (1.8f * density).coerceAtLeast(1.5f), paint)
    return bitmap
}

private fun stopPin(mode: VehicleMode, isCurrent: Boolean, density: Float): Bitmap {
    val dp = if (isCurrent) 34f else 28f
    val size = (dp * density).toInt().coerceAtLeast(24)
    val bitmap = createBitmap(size, size)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(size / 30f, size / 30f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Outer white halo + optional dark emphasis ring for active station
    if (isCurrent) {
        paint.color = android.graphics.Color.rgb(18, 20, 23)
        canvas.drawCircle(15f, 15f, 14.5f, paint)
    }
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(15f, 15f, if (isCurrent) 13f else 13.5f, paint)

    paint.color = modeColorInt(mode)
    canvas.drawCircle(15f, 15f, 11f, paint)

    drawModeSilhouette(canvas, mode)
    return bitmap
}

private fun vehiclePin(mode: VehicleMode, density: Float): Bitmap {
    val size = (30 * density).toInt().coerceAtLeast(24)
    val bitmap = createBitmap(size, size)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(size / 30f, size / 30f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = android.graphics.Color.WHITE
    canvas.drawRoundRect(1f, 1f, 29f, 29f, 10f, 10f, paint)
    paint.color = modeColorInt(mode)
    canvas.drawRoundRect(3f, 3f, 27f, 27f, 8f, 8f, paint)
    drawModeSilhouette(canvas, mode)
    return bitmap
}

/** Uber-style circular live tracking puck with rotated direction pointer */
private fun directionalVehiclePin(mode: VehicleMode, bearingDeg: Float, density: Float): Bitmap {
    val size = (36 * density).toInt().coerceAtLeast(28)
    val bitmap = createBitmap(size, size)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.scale(size / 36f, size / 36f)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    // Rotated direction triangle pointing along bearing (0 deg = North / up)
    canvas.save()
    canvas.rotate(bearingDeg, 18f, 18f)
    val arrow = AndroidPath().apply {
        moveTo(18f, 1.5f)
        lineTo(24.5f, 11.5f)
        lineTo(11.5f, 11.5f)
        close()
    }
    paint.color = android.graphics.Color.WHITE
    paint.style = Paint.Style.FILL
    canvas.drawPath(arrow, paint)
    paint.color = modeColorInt(mode)
    val innerArrow = AndroidPath().apply {
        moveTo(18f, 3.6f)
        lineTo(22.5f, 10.6f)
        lineTo(13.5f, 10.6f)
        close()
    }
    canvas.drawPath(innerArrow, paint)
    canvas.restore()

    // Crisp upright white-halo puck with mode silhouette
    paint.color = android.graphics.Color.WHITE
    canvas.drawCircle(18f, 18f, 12.8f, paint)
    paint.color = modeColorInt(mode)
    canvas.drawCircle(18f, 18f, 10.5f, paint)
    canvas.save()
    canvas.translate(6f, 6f)
    canvas.scale(24f / 30f, 24f / 30f)
    drawModeSilhouette(canvas, mode)
    canvas.restore()
    return bitmap
}

private fun drawModeSilhouette(canvas: android.graphics.Canvas, mode: VehicleMode) {
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 1.45f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
    }

    when (mode) {
        VehicleMode.TRAIN -> {
            // Pantograph bar + cab + headlights + rail legs
            canvas.drawLine(12f, 5.8f, 18f, 5.8f, strokePaint)
            canvas.drawLine(15f, 5.8f, 15f, 8f, strokePaint)
            canvas.drawRoundRect(9.5f, 8f, 20.5f, 19.5f, 2.5f, 2.5f, strokePaint)
            canvas.drawLine(9.5f, 14f, 20.5f, 14f, strokePaint)
            canvas.drawCircle(12.2f, 16.8f, 1f, fillPaint)
            canvas.drawCircle(17.8f, 16.8f, 1f, fillPaint)
            canvas.drawLine(11.5f, 19.5f, 9.5f, 23f, strokePaint)
            canvas.drawLine(18.5f, 19.5f, 20.5f, 23f, strokePaint)
        }
        VehicleMode.METRO -> {
            // Sleek tunnel arch + bullet nose + central light bar
            val arch = AndroidPath().apply {
                moveTo(7.5f, 20.5f)
                lineTo(7.5f, 14.5f)
                cubicTo(7.5f, 7f, 22.5f, 7f, 22.5f, 14.5f)
                lineTo(22.5f, 20.5f)
            }
            canvas.drawPath(arch, strokePaint)
            canvas.drawRoundRect(10.5f, 10.5f, 19.5f, 20.5f, 3.8f, 3.8f, strokePaint)
            canvas.drawLine(11f, 14.8f, 19f, 14.8f, strokePaint)
            canvas.drawLine(13f, 18f, 17f, 18f, strokePaint)
        }
        VehicleMode.BUS -> {
            // Wide bus windshield + side mirrors + wheels
            canvas.drawLine(8f, 10.5f, 6.8f, 10.5f, strokePaint)
            canvas.drawLine(22f, 10.5f, 23.2f, 10.5f, strokePaint)
            canvas.drawRoundRect(8f, 7.5f, 22f, 20f, 2.2f, 2.2f, strokePaint)
            canvas.drawLine(8f, 10.5f, 22f, 10.5f, strokePaint)
            canvas.drawLine(8f, 15.8f, 22f, 15.8f, strokePaint)
            canvas.drawCircle(11f, 18f, 1f, fillPaint)
            canvas.drawCircle(19f, 18f, 1f, fillPaint)
            canvas.drawLine(10.5f, 20f, 10.5f, 22.5f, strokePaint)
            canvas.drawLine(19.5f, 20f, 19.5f, 22.5f, strokePaint)
        }
        VehicleMode.FERRY -> {
            // Cabin + angled boat hull + waves
            canvas.drawRoundRect(11f, 7.5f, 19f, 11.8f, 1.2f, 1.2f, strokePaint)
            val hull = AndroidPath().apply {
                moveTo(7f, 13.5f)
                lineTo(8.5f, 11.8f)
                lineTo(21.5f, 11.8f)
                lineTo(23f, 13.5f)
                lineTo(20.8f, 17.5f)
                lineTo(9.2f, 17.5f)
                close()
            }
            canvas.drawPath(hull, strokePaint)
            val wave = AndroidPath().apply {
                moveTo(7f, 20.5f)
                lineTo(10f, 19.5f)
                lineTo(13f, 21.3f)
                lineTo(16f, 19.5f)
                lineTo(19f, 21.3f)
                lineTo(22.5f, 19.8f)
            }
            canvas.drawPath(wave, strokePaint)
        }
        VehicleMode.LIGHT_RAIL -> {
            // Diamond pantograph + narrow tram body + split glass
            val panto = AndroidPath().apply {
                moveTo(15f, 5.5f)
                lineTo(17.5f, 7.2f)
                lineTo(15f, 8.8f)
                lineTo(12.5f, 7.2f)
                close()
            }
            canvas.drawPath(panto, strokePaint)
            canvas.drawRoundRect(10f, 8.8f, 20f, 20f, 2.8f, 2.8f, strokePaint)
            canvas.drawLine(10f, 14.5f, 20f, 14.5f, strokePaint)
            canvas.drawLine(15f, 9f, 15f, 14.5f, strokePaint)
            canvas.drawCircle(15f, 17.3f, 1.1f, fillPaint)
            canvas.drawLine(11.5f, 20f, 10f, 22.8f, strokePaint)
            canvas.drawLine(18.5f, 20f, 20f, 22.8f, strokePaint)
        }
    }
}

@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        label,
        Modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelSmall,
        color = fg,
        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
    )
}

@Composable
private fun RouteMapCanvas(
    calls: List<Call>,
    vehicles: List<Vehicle>,
    selected: Vehicle?,
    activeIndex: Int?,
    animate: Boolean,
    onVehicleSelect: (Vehicle) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val transition = rememberInfiniteTransition(label = "route-flow")
    val phase by transition.animateFloat(
        0f,
        1f,
        infiniteRepeatable(tween(1450, easing = FastOutSlowInEasing), RepeatMode.Restart),
        label = "route-flow-phase",
    )
    var markerHitBoxes by remember { mutableStateOf(emptyList<Pair<Vehicle, Pair<Offset, Offset>>>()) }

    Canvas(
        modifier
            .semantics { contentDescription = "Schematic journey map with tappable vehicle markers" }
            .pointerInput(vehicles, markerHitBoxes) {
                detectTapGestures { tap ->
                    markerHitBoxes.firstOrNull { (_, box) ->
                        tap.x in box.first.x..box.second.x && tap.y in box.first.y..box.second.y
                    }?.first?.let(onVehicleSelect)
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val left = w * .08f
        val right = w * .92f
        val top = h * .18f
        val bottom = h * .80f
        val allCoordinates = calls.mapNotNull { c ->
            c.stop.lat?.let { lat -> c.stop.lon?.let { lon -> Call(Stop("", "", lat, lon)) } }
        } + vehicles.map { Call(Stop("", "", it.lat, it.lon)) }
        val points = calls.mapIndexed { index, call ->
            val stop = call.stop
            if (stop.lat != null && stop.lon != null && calls.count { it.stop.lat != null && it.stop.lon != null } >= 2) {
                geoPoint(stop.lat, stop.lon, allCoordinates, left, top, right, bottom)
            } else {
                val fraction = if (calls.size <= 1) .5f else index.toFloat() / (calls.size - 1)
                Offset(left + (right - left) * fraction, h * (.56f + .11f * kotlin.math.sin(index * .82f)))
            }
        }
        val route = Path().apply { points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }
        drawPath(route, muted.copy(alpha = .8f), style = Stroke(width = 7.dp.toPx(), cap = StrokeCap.Round))
        drawPath(route, accent.copy(alpha = .32f), style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        val current = activeIndex?.coerceIn(0, (points.size - 1).coerceAtLeast(0))
        if (current != null && current < points.lastIndex) {
            val a = points[current]
            val b = points[current + 1]
            val end = if (animate) phase else .65f
            val segment = Path().apply { moveTo(a.x, a.y); lineTo(a.x + (b.x - a.x) * end, a.y + (b.y - a.y) * end) }
            drawPath(segment, accent, style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round))
        }
        points.forEachIndexed { index, p ->
            val isCurrent = current == index
            drawCircle(if (isCurrent) accent else surface, radius = if (isCurrent) 7.dp.toPx() else 4.dp.toPx(), center = p)
            drawCircle(if (isCurrent) surface else muted, radius = if (isCurrent) 3.dp.toPx() else 1.6.dp.toPx(), center = p)
        }
        val hits = mutableListOf<Pair<Vehicle, Pair<Offset, Offset>>>()
        vehicles.forEach { vehicle ->
            val position = if (vehicle.lat.isFinite() && vehicle.lon.isFinite()) {
                geoPoint(vehicle.lat, vehicle.lon, allCoordinates, left, top, right, bottom)
            } else null
            if (position != null) {
                val isChosen = vehicle.id == selected?.id
                val r = if (isChosen) 13.dp.toPx() else 10.dp.toPx()
                drawCircle(surface, r + 3.dp.toPx(), position)
                drawCircle(officialLineColors("", vehicle.mode.name).first, r, position)
                drawCircle(Color.White, 3.dp.toPx(), position)
                hits += vehicle to (Offset(position.x - r - 10.dp.toPx(), position.y - r - 10.dp.toPx()) to Offset(position.x + r + 10.dp.toPx(), position.y + r + 10.dp.toPx()))
            }
        }
        markerHitBoxes = hits

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink.toArgbCompat()
            textSize = 11.sp.toPx()
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        val first = sanitizeRiderText(calls.firstOrNull()?.stop?.name?.substringBefore(',').orEmpty())
        val last = sanitizeRiderText(calls.lastOrNull()?.stop?.name?.substringBefore(',').orEmpty())
        drawContext.canvas.nativeCanvas.drawText(first, left, h * .96f, textPaint)
        val lastWidth = textPaint.measureText(last)
        drawContext.canvas.nativeCanvas.drawText(last, right - lastWidth, h * .96f, textPaint)
    }
}

@Composable
private fun StopTimeline(
    calls: List<Call>,
    defaultMode: String,
    currentIndex: Int?,
    animate: Boolean,
    estimated: Boolean,
    modifier: Modifier = Modifier,
    isDark: Boolean = false,
    vehicle: Vehicle? = null,
) {
    val listState = rememberLazyListState()
    var indicatorAlpha by remember { mutableFloatStateOf(0f) }
    var positioned by remember(calls.firstOrNull()?.stop?.id, calls.lastOrNull()?.stop?.id) { mutableStateOf(false) }

    // Real 1-second clock ticker for smooth time-based movement (NO fake 1.4s loop!)
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(animate, currentIndex) {
        if (!animate || currentIndex == null || currentIndex >= calls.lastIndex) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val targetFraction = remember(calls, currentIndex, vehicle, nowMs) {
        if (currentIndex != null && currentIndex in 0 until calls.lastIndex) {
            computeSegmentFraction(calls, currentIndex, vehicle, nowMs) ?: 0.15f
        } else 0f
    }
    val smoothFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 900, easing = FastOutSlowInEasing),
        label = "segmentProgress",
    )
    val pulse by rememberInfiniteTransition(label = "livePuckPulse").animateFloat(
        initialValue = 0.85f,
        targetValue = 1.45f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "livePuckRadius",
    )

    LaunchedEffect(currentIndex, positioned) {
        if (currentIndex != null && !positioned && currentIndex in calls.indices) {
            listState.scrollToItem((currentIndex - 1).coerceAtLeast(0))
            positioned = true
        }
    }
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress) {
            indicatorAlpha = 1f
        } else {
            delay(700)
            indicatorAlpha = 0f
        }
    }

    val scrollFraction by remember(calls.lastIndex) {
        derivedStateOf {
            (listState.firstVisibleItemIndex.toFloat() / max(1, calls.lastIndex)).coerceIn(0f, 1f)
        }
    }

    Box(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
    ) {
        if (calls.isEmpty()) {
            Text(
                "Stop times will appear when a service is selected.",
                Modifier.align(Alignment.Center).padding(18.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                itemsIndexed(calls, key = { i, call -> "${i}-${call.stop.id}" }) { index, call ->
                    val passed = currentIndex != null && index < currentIndex
                    val isCurrent = currentIndex == index
                    val isNext = currentIndex != null && index == currentIndex + 1
                    TimelineStopRow(
                        call = call,
                        defaultMode = defaultMode,
                        nextCallMode = calls.getOrNull(index + 1)?.mode?.name?.lowercase(),
                        index = index,
                        lastIndex = calls.lastIndex,
                        passed = passed,
                        current = isCurrent,
                        next = isNext,
                        segmentProgress = if (animate && currentIndex != null && currentIndex < calls.lastIndex) smoothFraction else null,
                        pulse = if (animate) pulse else 1f,
                        estimated = estimated,
                        isDark = isDark,
                    )
                }
            }
            if (calls.size > 5 && indicatorAlpha > .01f) {
                val thumbColor = MaterialTheme.colorScheme.primary
                val viewportFraction = (5f / calls.size).coerceIn(.13f, .75f)
                Canvas(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 3.dp)
                        .width(2.dp)
                        .fillMaxSize()
                        .padding(vertical = 8.dp),
                ) {
                    val trackH = size.height * viewportFraction
                    drawRoundRect(
                        thumbColor.copy(alpha = indicatorAlpha * .7f),
                        topLeft = Offset(0f, (size.height - trackH) * scrollFraction),
                        size = Size(size.width, trackH),
                        cornerRadius = CornerRadius(size.width),
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineStopRow(
    call: Call,
    defaultMode: String,
    nextCallMode: String? = null,
    index: Int,
    lastIndex: Int,
    passed: Boolean,
    current: Boolean,
    next: Boolean,
    segmentProgress: Float?,
    pulse: Float,
    estimated: Boolean,
    isDark: Boolean = false,
) {
    val callMode = call.mode?.name?.lowercase() ?: defaultMode
    val transferMode = if (call.isTransfer && !call.transferToLine.isNullOrBlank()) {
        inferTransferLegMode(call.transferToLine, nextCallMode ?: callMode)
    } else {
        callMode
    }
    val lineColor = resolveRouteLineColor(call.line, callMode, isDark, MaterialTheme.colorScheme.primary)
    val outline = MaterialTheme.colorScheme.outline
    val outlineVariant = MaterialTheme.colorScheme.outlineVariant
    val surface = MaterialTheme.colorScheme.surface
    val stopDisplayName = sanitizeRiderText(call.stop.name.substringBefore(',')).ifBlank { "Transit stop" }
    val arrPlat = formatPlatform(call.arrivalPlatform, callMode)
    val depPlat = formatPlatform(call.departurePlatform ?: call.platform, transferMode)
        ?.takeIf { plat ->
            !call.stop.name.contains(plat, ignoreCase = true) && !plat.equals(stopDisplayName, ignoreCase = true)
        }
    val rowHeight = if (call.isTransfer) 72.dp else 54.dp

    Row(
        Modifier.fillMaxWidth().height(rowHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(30.dp).height(rowHeight), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width / 2
                val middle = size.height / 2
                val top = if (index == 0) middle else 0f
                val bottom = if (index == lastIndex) middle else size.height
                drawLine(
                    if (passed) lineColor.copy(alpha = .55f) else lineColor.copy(alpha = .32f),
                    Offset(x, top),
                    Offset(x, bottom),
                    3.dp.toPx(),
                )
                // Time- & GPS-driven progress fill + live gliding train puck (NO looping fake arrow!)
                val prog = segmentProgress?.coerceIn(0f, 1f)
                if (current && index < lastIndex && prog != null) {
                    val endFill = if (prog <= 0.5f) middle + (size.height - middle) * (prog * 2f) else size.height
                    drawLine(lineColor, Offset(x, middle), Offset(x, endFill), 3.8.dp.toPx())
                    if (prog <= 0.5f) {
                        val puckY = middle + (size.height - middle) * (prog * 2f)
                        drawCircle(lineColor.copy(alpha = (1.45f - pulse).coerceIn(0f, 0.35f)), 9.dp.toPx() * pulse, Offset(x, puckY))
                        drawCircle(Color.White, 6.2.dp.toPx(), Offset(x, puckY))
                        drawCircle(lineColor, 4.4.dp.toPx(), Offset(x, puckY))
                    }
                } else if (next && prog != null) {
                    if (prog > 0.5f) {
                        val endFill = middle * ((prog - 0.5f) * 2f)
                        drawLine(lineColor, Offset(x, 0f), Offset(x, endFill), 3.8.dp.toPx())
                        drawCircle(lineColor.copy(alpha = (1.45f - pulse).coerceIn(0f, 0.35f)), 9.dp.toPx() * pulse, Offset(x, endFill))
                        drawCircle(Color.White, 6.2.dp.toPx(), Offset(x, endFill))
                        drawCircle(lineColor, 4.4.dp.toPx(), Offset(x, endFill))
                    }
                }
            }
            Canvas(Modifier.size(16.dp)) {
                val radius = size.minDimension / 2f
                if (next && segmentProgress != null) {
                    drawCircle(lineColor.copy(alpha = .12f + .16f * segmentProgress), radius)
                }
                drawCircle(if (current || next || call.isTransfer) lineColor else surface, radius * .48f)
                drawCircle(if (current || next || call.isTransfer) lineColor else outlineVariant.takeIf { passed } ?: outline, radius * .48f, style = Stroke(1.5.dp.toPx()))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stopDisplayName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (current || next || call.isTransfer) FontWeight.Bold else FontWeight.Normal,
                color = if (passed) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (call.isTransfer && !call.transferToLine.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        buildString {
                            if (arrPlat != null) append("Arrive ").append(arrPlat).append(" · ")
                            append("Change to")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ModeBadge(call.transferToLine, transferMode)
                    if (depPlat != null) {
                        Text("· $depPlat", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else if (current || next) {
                Text(
                    if (current && estimated) "Estimated previous stop"
                    else if (current) "Last reported stop"
                    else if (estimated) "Estimated next stop"
                    else "Next stop",
                    style = MaterialTheme.typography.labelSmall,
                    color = lineColor,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(end = 4.dp)) {
            Text(
                riderTime(call.time, LocalTwelveHourClock.current),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!call.isTransfer && depPlat != null) {
                Text(
                    depPlat,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(5.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
    }
}

private fun matchCurrentStop(
    journey: Journey?,
    vehicle: Vehicle?,
    isDemo: Boolean,
    nowMs: Long = System.currentTimeMillis(),
): Int? {
    if (journey == null || vehicle == null) return null
    if (!isVehicleFresh(vehicle.observedAt, nowMs)) return null
    vehicle.stopId?.let { id ->
        val index = journey.calls.indexOfFirst { it.stop.id == id }
        if (index >= 0) return when (vehicle.currentStatus?.uppercase()) {
            "STOPPED_AT" -> index
            "IN_TRANSIT_TO", "INCOMING_AT" -> (index - 1).takeIf { it >= 0 }
            else -> null
        }
    }
    if (isDemo || vehicle.source.equals("sample", ignoreCase = true)) {
        val nearest = journey.calls.mapIndexedNotNull { index, call ->
            val lat = call.stop.lat ?: return@mapIndexedNotNull null
            val lon = call.stop.lon ?: return@mapIndexedNotNull null
            index to distanceMeters(vehicle.lat, vehicle.lon, lat, lon)
        }.minByOrNull { it.second }
        if (nearest != null && nearest.second < 1_500) return nearest.first
    }
    return null
}

private fun geoPoint(lat: Double, lon: Double, calls: List<Call>, left: Float, top: Float, right: Float, bottom: Float): Offset {
    val coords = calls.mapNotNull { c -> if (c.stop.lat != null && c.stop.lon != null) c.stop.lat to c.stop.lon else null }
    if (coords.size < 2) return Offset((left + right) / 2, (top + bottom) / 2)
    val minLat = coords.minOf { it.first }
    val maxLat = coords.maxOf { it.first }
    val minLon = coords.minOf { it.second }
    val maxLon = coords.maxOf { it.second }
    val latRange = (maxLat - minLat).coerceAtLeast(.0001)
    val lonRange = (maxLon - minLon).coerceAtLeast(.0001)
    val x = ((lon - minLon) / lonRange).toFloat()
    val y = ((maxLat - lat) / latRange).toFloat()
    return Offset(left + (right - left) * x, top + (bottom - top) * y)
}

private fun distanceMeters(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
    val dLat = Math.toRadians(bLat - aLat)
    val dLon = Math.toRadians(bLon - aLon)
    val x = dLon * kotlin.math.cos(Math.toRadians((aLat + bLat) / 2))
    val y = dLat
    return 6_371_000 * kotlin.math.sqrt(x * x + y * y)
}

internal fun ageText(epoch: Long?, nowMs: Long = System.currentTimeMillis()): String {
    if (epoch == null) return "time unknown"
    val seconds = ((nowMs - epoch) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m"
        else -> "${seconds / 3600}h"
    }
}

private fun Color.toArgbCompat(): Int =
    android.graphics.Color.argb((alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt())
