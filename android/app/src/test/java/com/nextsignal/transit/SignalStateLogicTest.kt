package com.nextsignal.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalStateLogicTest {
    @Test fun rankNearbyStopsPreservesClosestHubOverDistantTrainStationAndCapsBusStops() {
        val userLat = -33.8007
        val userLon = 151.2850 // Manly Wharf

        val distantTrain = Stop(
            id = "206510",
            name = "St Leonards Station",
            lat = -33.8226,
            lon = 151.1945,
            mode = VehicleMode.TRAIN,
            modes = listOf(VehicleMode.TRAIN),
            distanceMeters = 8700,
            isHub = true,
        )
        val closestWharf = Stop(
            id = "10102027",
            name = "Manly Wharf",
            lat = -33.8005,
            lon = 151.2851,
            mode = VehicleMode.FERRY,
            modes = listOf(VehicleMode.FERRY),
            distanceMeters = 25,
            isHub = true,
        )
        val busStops = (1..12).map { i ->
            Stop(
                id = "20950$i",
                name = "Belgrave St opp Gilbert Park $i",
                lat = -33.8000 + i * 0.0003,
                lon = 151.2855,
                mode = VehicleMode.BUS,
                modes = listOf(VehicleMode.BUS),
                distanceMeters = 60 + i * 25,
                isHub = false,
            )
        }

        val ranked = rankNearbyStops(listOf(distantTrain) + busStops + listOf(closestWharf), userLat, userLon)
        assertEquals("10102027", ranked.first().id)
        assertEquals(4, ranked.size) // 2 hubs + 2 bus stops
        assertEquals(2, ranked.count { it.isHub })
        assertEquals(2, ranked.count { !it.isHub })
    }

    @Test fun rankNearbyStopsComputesHaversineWhenDistanceMetersMissing() {
        val stops = listOf(
            Stop("far", "Far Station", -33.8830, 151.2068, mode = VehicleMode.TRAIN, isHub = true),
            Stop("near", "Victoria Cross Metro", -33.8376, 151.2073, mode = VehicleMode.METRO, isHub = true),
        )
        val ranked = rankNearbyStops(stops, -33.8375, 151.2073)
        assertEquals("near", ranked.first().id)
        assertTrue((ranked.first().distanceMeters ?: Int.MAX_VALUE) < 50)
    }

    @Test fun viewportContainmentAndMinorMoveSkipRedundantFetches() {
        val initialVisible = MapViewport(-33.90, -33.84, 151.18, 151.24, zoom = 12.0)
        val padded = padViewport(initialVisible, 1.25)
        val now = 1_000_000L

        // Slight pan well inside 1.25x padded bbox within 10s -> skip fetch
        val slightPan = MapViewport(-33.895, -33.835, 151.185, 151.245, zoom = 12.1)
        assertFalse(
            shouldFetchViewportVehicles(
                visible = slightPan,
                lastVisible = initialVisible,
                lastFetchedPadded = padded,
                lastFetchedAt = now - 3_000L,
                lastMode = VehicleMode.TRAIN,
                currentMode = VehicleMode.TRAIN,
                nowMs = now,
            ),
        )

        // Large pan outside 1.25x padded bbox -> must fetch
        val farPan = MapViewport(-33.82, -33.76, 151.00, 151.06, zoom = 12.0)
        assertTrue(
            shouldFetchViewportVehicles(
                visible = farPan,
                lastVisible = initialVisible,
                lastFetchedPadded = padded,
                lastFetchedAt = now - 3_000L,
                lastMode = VehicleMode.TRAIN,
                currentMode = VehicleMode.TRAIN,
                nowMs = now,
            ),
        )

        // Filter change -> must fetch
        assertTrue(
            shouldFetchViewportVehicles(
                visible = slightPan,
                lastVisible = initialVisible,
                lastFetchedPadded = padded,
                lastFetchedAt = now - 1_000L,
                lastMode = VehicleMode.TRAIN,
                currentMode = VehicleMode.BUS,
                nowMs = now,
            ),
        )
    }

    @Test fun cachedLocationComparatorPrefersFreshFixOverStaleAccurateFix() {
        val now = 1_798_406_400_000L
        val staleAccurate = LocationFix(
            provider = "fused",
            lat = -33.8830,
            lon = 151.2068,
            timeMs = now - 600_000L,
            accuracyMeters = 5f,
        )
        val freshLessAccurate = LocationFix(
            provider = "gps",
            lat = -33.8007,
            lon = 151.2850,
            timeMs = now - 4_000L,
            accuracyMeters = 25f,
        )
        val sorted = listOf(staleAccurate, freshLessAccurate).sortedWith(cachedLocationComparator())
        assertEquals("gps", sorted.first().provider)
    }

    @Test fun nearbyBusFallbackRestrictedStrictlyToTrainAndMetroStations() {
        val manlyWharf = Stop(
            id = "10102027",
            name = "Manly Wharf",
            lat = -33.8007,
            lon = 151.2850,
            mode = VehicleMode.FERRY,
            modes = listOf(VehicleMode.FERRY, VehicleMode.BUS),
            isHub = true,
        )
        val ferryDeparture = Journey(
            id = "f1-1",
            line = "F1",
            destination = "Circular Quay",
            mode = VehicleMode.FERRY,
            calls = emptyList(),
        )
        assertFalse(shouldLoadNearbyBusAlternatives(manlyWharf, listOf(ferryDeparture)))
        assertFalse(shouldLoadNearbyBusAlternatives(manlyWharf, emptyList()))

        val bondiBusStop = Stop(
            id = "202611",
            name = "Campbell Pde opp Bondi Pavilion",
            lat = -33.8915,
            lon = 151.2767,
            mode = VehicleMode.BUS,
            modes = listOf(VehicleMode.BUS),
            isHub = false,
        )
        val busDeparture = Journey(
            id = "333-1",
            line = "333",
            destination = "Circular Quay",
            mode = VehicleMode.BUS,
            calls = emptyList(),
        )
        assertFalse(shouldLoadNearbyBusAlternatives(bondiBusStop, listOf(busDeparture)))
        assertFalse(shouldLoadNearbyBusAlternatives(bondiBusStop, emptyList()))

        val lightRailStop = Stop(
            id = "200044",
            name = "Town Hall Light Rail",
            mode = VehicleMode.LIGHT_RAIL,
            modes = listOf(VehicleMode.LIGHT_RAIL),
            isHub = true,
        )
        assertFalse(shouldLoadNearbyBusAlternatives(lightRailStop, emptyList()))

        val centralStation = Stop(
            id = "200060",
            name = "Central Station, Sydney",
            mode = VehicleMode.TRAIN,
            modes = listOf(VehicleMode.TRAIN, VehicleMode.BUS),
            isHub = true,
        )
        assertTrue(shouldLoadNearbyBusAlternatives(centralStation, emptyList()))

        val victoriaCrossMetro = Stop(
            id = "206020",
            name = "Victoria Cross Station",
            mode = VehicleMode.METRO,
            modes = listOf(VehicleMode.METRO),
            isHub = true,
        )
        assertTrue(shouldLoadNearbyBusAlternatives(victoriaCrossMetro, emptyList()))

        val stationByNameOnly = Stop(id = "206510", name = "St Leonards Station")
        assertTrue(shouldLoadNearbyBusAlternatives(stationByNameOnly, emptyList()))
    }

    @Test fun freshElapsedFixRejectsStaleSystemCachedFixes() {
        val startedAt = 100_000_000_000L // 100s uptime
        val now = 101_000_000_000L       // 101s uptime
        // 24s old cached fix -> rejected
        assertFalse(
            isFreshElapsedFix(
                fixElapsedNanos = now - 24_000_000_000L,
                nowElapsedNanos = now,
                startedAtElapsedNanos = startedAt,
            ),
        )
        // 2s old fix generated before request started -> rejected
        assertFalse(
            isFreshElapsedFix(
                fixElapsedNanos = startedAt - 2_000_000_000L,
                nowElapsedNanos = now,
                startedAtElapsedNanos = startedAt,
            ),
        )
        // Fresh fix generated after request started -> accepted
        assertTrue(
            isFreshElapsedFix(
                fixElapsedNanos = startedAt + 600_000_000L,
                nowElapsedNanos = now,
                startedAtElapsedNanos = startedAt,
            ),
        )
    }
}
