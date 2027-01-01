package com.nextsignal.transit

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val ACTIVE_LOCATION_TIMEOUT_MS = 7_500L
private const val GPS_PREFERENCE_GRACE_MS = 1_200L
private const val OVERALL_LOCATION_TIMEOUT_MS = 10_000L
private const val MAX_ACTIVE_FIX_AGE_MS = 3_000L
internal const val FAST_CACHE_MAX_AGE_MS = 45_000L
internal const val FAST_CACHE_MAX_ACCURACY_METERS = 100f
internal const val FALLBACK_CACHE_MAX_AGE_MS = 5 * 60_000L
internal const val APPROXIMATE_ACCURACY_THRESHOLD_METERS = 300f
private const val FUSED_PROVIDER_NAME = "fused"

data class NearbyLocationResult(
    val lat: Double,
    val lon: Double,
    val accuracyMeters: Float,
    val ageMs: Long,
    val isApproximate: Boolean,
)

/** Gets a foreground, one-shot location fix. The caller must request location permission first. */
suspend fun nearbyLocation(context: Context): Pair<Double, Double> {
    val result = nearbyLocationResult(context)
    return result.lat to result.lon
}

/** Gets a foreground, one-shot location fix along with accuracy, age, and coarse/approximate metadata. */
@Suppress("MissingPermission")
suspend fun nearbyLocationResult(context: Context): NearbyLocationResult = withTimeout(OVERALL_LOCATION_TIMEOUT_MS) {
    val appContext = context.applicationContext
    val hasFine = appContext.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasCoarse = appContext.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    check(hasFine || hasCoarse) { "Location permission is required to find nearby stops." }

    val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val activeCandidates = buildList {
        if (hasFine) add(LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }
    val allCacheCandidates = buildList {
        if (hasFine) add(LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
        add(LocationManager.NETWORK_PROVIDER)
    }

    // Fast path: return a fresh, accurate cached fix immediately for snappy Nearby indoors.
    val nowMs = System.currentTimeMillis()
    val cached = allCacheCandidates
        .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
        .map { LocationFix(it.provider ?: "", it.latitude, it.longitude, it.time, it.accuracy) }
        .sortedWith(cachedLocationComparator())
    val freshCached = cached.firstOrNull { isFastPathCachedFix(it, nowMs) }
    if (freshCached != null) {
        return@withTimeout toNearbyLocationResult(
            lat = freshCached.lat,
            lon = freshCached.lon,
            accuracyMeters = freshCached.accuracyMeters,
            timeMs = freshCached.timeMs,
            nowMs = nowMs,
            hasFine = hasFine,
        )
    }

    val enabledProviders = activeCandidates.filterTo(linkedSetOf()) { provider ->
        runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
    }
    val providersToQuery = selectActiveProviders(
        enabledProviders = enabledProviders,
        sdkInt = Build.VERSION.SDK_INT,
        hasFine = hasFine,
    )

    val activeFix = if (providersToQuery.isNotEmpty()) {
        acquireActiveFix(manager, providersToQuery, preferGps = hasFine)
    } else null

    val completedAtMs = System.currentTimeMillis()
    if (activeFix != null) {
        return@withTimeout toNearbyLocationResult(
            lat = activeFix.latitude,
            lon = activeFix.longitude,
            accuracyMeters = activeFix.accuracy,
            timeMs = activeFix.time.takeIf { it > 0L } ?: completedAtMs,
            nowMs = completedAtMs,
            hasFine = hasFine,
        )
    }

    val fallback = cached.firstOrNull { isFallbackCachedFixAllowed(it, completedAtMs) }
    if (fallback != null) {
        return@withTimeout toNearbyLocationResult(
            lat = fallback.lat,
            lon = fallback.lon,
            accuracyMeters = fallback.accuracyMeters,
            timeMs = fallback.timeMs,
            nowMs = completedAtMs,
            hasFine = hasFine,
        )
    }

    if (enabledProviders.isEmpty()) {
        error("Turn on location services to find nearby stops.")
    } else {
        error("Could not get your location yet. Search by name or try again.")
    }
}

internal data class LocationFix(
    val provider: String,
    val lat: Double,
    val lon: Double,
    val timeMs: Long,
    val accuracyMeters: Float,
)

internal fun selectActiveProviders(
    enabledProviders: Set<String>,
    sdkInt: Int,
    hasFine: Boolean,
): List<String> = buildList {
    if (hasFine && LocationManager.GPS_PROVIDER in enabledProviders) {
        add(LocationManager.GPS_PROVIDER)
    }
    if (sdkInt >= Build.VERSION_CODES.S && FUSED_PROVIDER_NAME in enabledProviders) {
        add(FUSED_PROVIDER_NAME)
    }
    if (FUSED_PROVIDER_NAME !in this && LocationManager.NETWORK_PROVIDER in enabledProviders) {
        add(LocationManager.NETWORK_PROVIDER)
    }
}

internal fun isFastPathCachedFix(fix: LocationFix, nowMs: Long): Boolean {
    val ageMs = (nowMs - fix.timeMs).coerceAtLeast(0L)
    return ageMs <= FAST_CACHE_MAX_AGE_MS && fix.accuracyMeters <= FAST_CACHE_MAX_ACCURACY_METERS
}

internal fun isFallbackCachedFixAllowed(fix: LocationFix, nowMs: Long): Boolean {
    val ageMs = (nowMs - fix.timeMs).coerceAtLeast(0L)
    return ageMs <= FALLBACK_CACHE_MAX_AGE_MS
}

internal fun toNearbyLocationResult(
    lat: Double,
    lon: Double,
    accuracyMeters: Float,
    timeMs: Long,
    nowMs: Long,
    hasFine: Boolean,
): NearbyLocationResult {
    val ageMs = (nowMs - timeMs).coerceAtLeast(0L)
    return NearbyLocationResult(
        lat = lat,
        lon = lon,
        accuracyMeters = accuracyMeters,
        ageMs = ageMs,
        isApproximate = !hasFine || accuracyMeters > APPROXIMATE_ACCURACY_THRESHOLD_METERS,
    )
}

internal fun cachedLocationComparator(): Comparator<LocationFix> =
    compareByDescending<LocationFix> { it.timeMs }.thenBy { it.accuracyMeters }

internal fun isFreshElapsedFix(
    fixElapsedNanos: Long,
    nowElapsedNanos: Long,
    startedAtElapsedNanos: Long = 0L,
    maxAgeMs: Long = MAX_ACTIVE_FIX_AGE_MS,
): Boolean {
    if (fixElapsedNanos <= 0L || nowElapsedNanos <= 0L) return false
    if (startedAtElapsedNanos > 0L && fixElapsedNanos < startedAtElapsedNanos - 500_000_000L) return false
    val ageMs = (nowElapsedNanos - fixElapsedNanos) / 1_000_000L
    return ageMs <= maxAgeMs
}

@Suppress("MissingPermission")
private suspend fun acquireActiveFix(
    manager: LocationManager,
    providersToQuery: List<String>,
    preferGps: Boolean,
): Location? = withTimeoutOrNull(ACTIVE_LOCATION_TIMEOUT_MS) {
    coroutineScope {
        val jobs = providersToQuery.associateWith { provider ->
            async { requestFreshUpdate(manager, provider) }
        }
        val gpsJob = if (preferGps) jobs[LocationManager.GPS_PROVIDER] else null
        val otherJobs = jobs.filterKeys { it != LocationManager.GPS_PROVIDER }.values.toList()

        if (gpsJob != null && otherJobs.isNotEmpty()) {
            // Race GPS and FUSED/NETWORK concurrently; prefer GPS when fine permission is granted.
            val firstResult = select<Pair<String, Location?>> {
                gpsJob.onAwait { LocationManager.GPS_PROVIDER to it }
                otherJobs.forEach { other ->
                    other.onAwait { "OTHER" to it }
                }
            }
            if (firstResult.first == LocationManager.GPS_PROVIDER && firstResult.second != null) {
                jobs.values.forEach { it.cancel() }
                return@coroutineScope firstResult.second
            }
            val fallbackFix = firstResult.second
            val gpsGraceFix = if (gpsJob.isActive) {
                if (fallbackFix != null) {
                    withTimeoutOrNull(GPS_PREFERENCE_GRACE_MS) { gpsJob.await() }
                } else {
                    gpsJob.await()
                }
            } else {
                runCatching { gpsJob.await() }.getOrNull()
            }
            val best = gpsGraceFix ?: fallbackFix ?: otherJobs.firstNotNullOfOrNull { job ->
                runCatching { job.await() }.getOrNull()
            }
            jobs.values.forEach { it.cancel() }
            best
        } else {
            val singleJob = gpsJob ?: otherJobs.firstOrNull()
            val result = singleJob?.await()
            jobs.values.forEach { it.cancel() }
            result
        }
    }
}

@Suppress("MissingPermission")
private suspend fun requestFreshUpdate(manager: LocationManager, provider: String): Location? =
    runCatching {
        val startedAtElapsedNanos = SystemClock.elapsedRealtimeNanos()
        suspendCancellableCoroutine { continuation ->
            val listener = object : LocationListener {
                override fun onLocationChanged(result: Location) {
                    if (!isFreshElapsedFix(
                            fixElapsedNanos = result.elapsedRealtimeNanos,
                            nowElapsedNanos = SystemClock.elapsedRealtimeNanos(),
                            startedAtElapsedNanos = startedAtElapsedNanos,
                        )
                    ) {
                        return
                    }
                    runCatching { manager.removeUpdates(this) }
                    if (continuation.isActive) continuation.resume(result)
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }
            continuation.invokeOnCancellation {
                runCatching { manager.removeUpdates(listener) }
            }

            try {
                manager.requestLocationUpdates(
                    provider,
                    0L,
                    0f,
                    listener,
                    Looper.getMainLooper(),
                )
            } catch (_: SecurityException) {
                runCatching { manager.removeUpdates(listener) }
                if (continuation.isActive) continuation.resume(null)
            } catch (_: IllegalArgumentException) {
                runCatching { manager.removeUpdates(listener) }
                if (continuation.isActive) continuation.resume(null)
            }
        }
    }.getOrNull()
