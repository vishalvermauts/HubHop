package com.nextsignal.transit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.time.Instant
import java.time.LocalTime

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

    @Test fun h1AndL7InitialStationAndCommuteSavedChecksWorkCorrectly() {
        val home = Stop("216210", "Sefton")
        val work = Stop("200060", "Central")
        val parra = Stop("215020", "Parramatta")

        assertEquals(home, resolveInitialStation(home, parra, work))
        assertEquals(parra, resolveInitialStation(null, parra, work))
        assertEquals(work, resolveInitialStation(null, null, work))

        val dupes = listOf(
            SavedCommute("home-to-work", "Home to Work", home, work),
            SavedCommute("home-to-work", "Home to Work", parra, work),
            SavedCommute("work-to-home", "Work to Home", work, home),
        )
        val deduped = dedupeCommutes(dupes)
        assertEquals(2, deduped.size)
        assertTrue(isCommuteSaved(deduped, home, work))
        assertFalse(isCommuteSaved(deduped, parra, work))
        assertFalse(isCommuteSaved(deduped, home, home))
        assertFalse(isCommuteSaved(deduped, null, work))
    }

    @Test fun h2TrackedJourneyExpiryClearsTripsMoreThan30MinutesPastArrival() {
        val arrivalMs = Instant.parse("2027-01-01T04:00:00Z").toEpochMilli()
        val trip = Journey(
            id = "trip-1",
            line = "T2",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = emptyList(),
            arrival = "2027-01-01T04:00:00Z",
        )
        assertFalse(isTrackedJourneyExpired(trip, nowMs = arrivalMs + 29 * 60_000L))
        assertTrue(isTrackedJourneyExpired(trip, nowMs = arrivalMs + 31 * 60_000L))
    }

    @Test fun h4TimetablePagingAdvancesMinuteOnBoundaryAndDeduplicatesRows() {
        assertEquals("14:25", resolveNextTimetableTime("14:25", "12:00"))
        assertEquals("14:26", resolveNextTimetableTime("14:25", "14:25"))
        assertNull(resolveNextTimetableTime("23:59", "23:59"))

        val j1 = Journey("t1", "T1", "Central", VehicleMode.TRAIN, emptyList(), departure = "2027-01-01T03:00:00Z")
        val j1Updated = j1.copy(status = "Live", platform = "18")
        val j2 = Journey("t2", "T2", "Parramatta", VehicleMode.TRAIN, emptyList(), departure = "2027-01-01T03:05:00Z")
        val merged = mergeTimetableJourneys(listOf(j1), listOf(j1Updated, j2))
        assertEquals(2, merged.size)
        assertEquals("Live", merged[0].status)
        assertEquals("18", merged[0].platform)
        assertEquals("t2", merged[1].id)
    }

    @Test fun h5MergeUpdatedJourneyUpdatesStatusTimesPlatformAndPreservesFullCalls() {
        val stopA = Stop("216210", "Sefton")
        val stopB = Stop("214110", "Lidcombe")
        val stopC = Stop("200060", "Central")
        val fullTrip = Journey(
            id = "trip-1",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = listOf(
                Call(stopA, time = "2027-01-01T01:00:00Z", platform = "1"),
                Call(stopB, time = "2027-01-01T01:10:00Z", platform = "3"),
                Call(stopC, time = "2027-01-01T01:35:00Z", arrivalPlatform = "19"),
            ),
            platform = "1",
            status = "Live",
            departure = "2027-01-01T01:00:00Z",
            expected = "2027-01-01T01:00:00Z",
        )
        val departureSummaryUpdate = Journey(
            id = "trip-1",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = listOf(Call(stopA, time = "2027-01-01T01:12:00Z", platform = "2")),
            platform = "2",
            status = "Cancelled",
            expected = "2027-01-01T01:12:00Z",
        )
        val merged = mergeUpdatedJourney(fullTrip, departureSummaryUpdate)
        assertEquals("Cancelled", merged.status)
        assertEquals("2", merged.platform)
        assertEquals("2027-01-01T01:12:00Z", merged.expected)
        assertEquals(3, merged.calls.size)
        assertEquals("2", merged.calls[0].platform)
        assertEquals("2027-01-01T01:12:00Z", merged.calls[0].time)
        assertEquals("214110", merged.calls[1].stop.id)
    }

    @Test fun m3M4M5PlannerValidationAndStaleScheduleReset() {
        val sefton = Stop("216210", "Sefton")
        val central = Stop("200060", "Central")

        // M3: arriveBy with null time returns prompt
        val arriveNoTime = validatePlanInputs(
            origin = sefton,
            originQuery = "Sefton",
            originMatches = emptyList(),
            destination = central,
            destinationQuery = "Central",
            destinationMatches = emptyList(),
            arriveBy = true,
            departureTime = null,
        )
        assertEquals("Choose an arrival time before searching.", arriveNoTime.error)

        // M5: unresolved origin or destination auto-resolves exact/single match or shows feedback
        val unresolvedEmpty = validatePlanInputs(
            origin = sefton,
            originQuery = "Sefton",
            originMatches = emptyList(),
            destination = null,
            destinationQuery = "Parramatta",
            destinationMatches = emptyList(),
            arriveBy = false,
            departureTime = null,
        )
        assertEquals("Choose a destination stop from the list.", unresolvedEmpty.error)

        val autoResolvedSingle = validatePlanInputs(
            origin = sefton,
            originQuery = "Sefton",
            originMatches = emptyList(),
            destination = null,
            destinationQuery = "Centr",
            destinationMatches = listOf(central),
            arriveBy = false,
            departureTime = null,
        )
        assertNull(autoResolvedSingle.error)
        assertEquals(central, autoResolvedSingle.destination)

        // M4: stale past time for today detected
        assertTrue(
            isSchedulePastForToday(
                date = "2027-01-01",
                time = "09:15",
                todayDate = "2027-01-01",
                nowTime = LocalTime.of(10, 30),
            ),
        )
        assertFalse(
            isSchedulePastForToday(
                date = "2027-01-02",
                time = "09:15",
                todayDate = "2027-01-01",
                nowTime = LocalTime.of(10, 30),
            ),
        )
    }

    @Test fun m6RequestRethrowsCancellationExceptionWhenCancelledJobFails() = runBlocking {
        var thrown: Throwable? = null
        lateinit var job: kotlinx.coroutines.Job
        job = launch {
            try {
                request {
                    job.cancel()
                    throw SocketTimeoutException("late socket failure")
                }
            } catch (t: Throwable) {
                thrown = t
            }
        }
        job.join()
        assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
    }

    @Test fun m8AndM10StaleVehicleCacheAndUpcomingDeparturesFilter() {
        val nowMs = 1_798_765_432_000L
        val cachedTs = nowMs - 240_000L
        val staleSnapshot = VehicleSnapshot(
            vehicles = listOf(Vehicle("v1", "t1", VehicleMode.TRAIN, -33.88, 151.20, observedAt = cachedTs)),
            fetchedAt = cachedTs,
            unavailableFeeds = listOf("lightrail_iw"),
            isStaleCache = true,
            cacheError = null,
        )
        val outcome = resolveVehicleSnapshotOutcome(
            loaded = staleSnapshot,
            previousFetchedAt = nowMs - 600_000L,
            filterFresh = false,
            nowMs = nowMs,
        )
        assertEquals(cachedTs, outcome.fetchedAt)
        assertTrue(outcome.vehicleError!!.startsWith("Showing cached positions from "))
        assertEquals(listOf("lightrail_iw"), outcome.unavailableFeeds)

        // M10 upcomingDepartures drops >60s past rows
        val pastIso = Instant.ofEpochMilli(nowMs - 90_000L).toString()
        val futureIso = Instant.ofEpochMilli(nowMs + 180_000L).toString()
        val deps = listOf(
            Journey("past", "T1", "Central", VehicleMode.TRAIN, emptyList(), departure = pastIso),
            Journey("future", "T2", "Central", VehicleMode.TRAIN, emptyList(), departure = futureIso),
        )
        assertEquals(listOf("future"), upcomingDepartures(deps, nowMs).map { it.id })
    }

    @Test fun m12AndL2FavoriteDowngradesStaleStatusAndFindsTodaysMatch() {
        val yesterdayTrip = Journey(
            id = "old-trip-id",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = listOf(Call(Stop("216210", "Sefton")), Call(Stop("200060", "Central"))),
            status = "Live",
            departure = "2026-12-31T08:05:00+11:00",
            expected = "2026-12-31T08:06:00+11:00",
            serviceDate = "2026-12-31",
        )
        val downgraded = normalizeStaleFavorite(yesterdayTrip, todayDate = "2027-01-01")
        assertEquals("Scheduled", downgraded.status)
        assertNull(downgraded.expected)

        val todayTrip = yesterdayTrip.copy(
            id = "new-trip-id",
            departure = "2027-01-01T08:06:00+11:00",
            expected = "2027-01-01T08:06:00+11:00",
            serviceDate = "2027-01-01",
        )
        val otherLine = todayTrip.copy(id = "other", line = "T1", departure = "2027-01-01T08:05:00+11:00")
        assertEquals(todayTrip, findMatchingTodaysService(yesterdayTrip, listOf(otherLine, todayTrip)))
        assertNotEquals(journeyFavoriteKey(yesterdayTrip), journeyFavoriteKey(todayTrip))
    }

    @Test fun m13AndR2BusEnrichmentTrimsToSingleLegPrefers80KmStopAndPreservesCityCircleCleanup() {
        // R2 cleanup invariants
        assertEquals("Park St", cleanDestinationQueryForEnrichment("City Park St", "200060", "Central"))
        assertEquals("Circular Quay", cleanDestinationQueryForEnrichment("City Circle", "200060", "Central"))
        assertEquals("Museum", cleanDestinationQueryForEnrichment("City Circle", "200020", "Circular Quay"))
        assertEquals("Bondi Junction", cleanDestinationQueryForEnrichment("Bondi Junction - To City", "200060", "Central"))

        // 80km bus destination preference
        val sydneyBusStop = Stop("20001", "Park St", lat = -33.873, lon = 151.207, mode = VehicleMode.BUS)
        val regionalStop = Stop("99999", "Park St, Goulburn", lat = -34.754, lon = 149.718, mode = VehicleMode.BUS)
        val picked = selectEnrichmentDestStop(
            mode = VehicleMode.BUS,
            candidates = listOf(regionalStop, sydneyBusStop),
            refLat = -33.883,
            refLon = 151.206,
        )
        assertEquals("20001", picked?.id)

        // Single-leg trimming when enriched journey has 2 transit legs
        val baseBus = Journey(
            id = "bus-412",
            line = "412",
            destination = "Campsie",
            mode = VehicleMode.BUS,
            calls = listOf(Call(Stop("20001", "Town Hall"))),
            departure = "2027-01-01T02:00:00Z",
        )
        val multiLegEnriched = Journey(
            id = "bus-412",
            line = "412",
            destination = "Central",
            mode = VehicleMode.BUS,
            calls = listOf(
                Call(Stop("20001", "Town Hall"), time = "2027-01-01T02:00:00Z", line = "412"),
                Call(Stop("219410", "Campsie"), time = "2027-01-01T02:35:00Z", line = "412", isTransfer = true, transferToLine = "T3"),
                Call(Stop("200060", "Central"), time = "2027-01-01T02:55:00Z", line = "T3"),
            ),
            legs = listOf(
                JourneyLeg(mode = "bus", line = "412", from = "Town Hall", to = "Campsie", departure = "2027-01-01T02:00:00Z", arrival = "2027-01-01T02:35:00Z", tripId = "bus-412"),
                JourneyLeg(mode = "train", line = "T3", from = "Campsie", to = "Central", departure = "2027-01-01T02:40:00Z", arrival = "2027-01-01T02:55:00Z", tripId = "train-t3"),
            ),
        )
        val trimmed = mergeEnrichedSingleLegJourney(baseBus, multiLegEnriched)
        assertEquals(2, trimmed.calls.size)
        assertEquals(listOf("20001", "219410"), trimmed.calls.map { it.stop.id })
        assertEquals(1, trimmed.legs.size)
        assertEquals("412", trimmed.legs.first().line)
    }

    @Test fun m16DiagramModeFetchesTrain200AndMetro50ConcurrentlyAndToleratesPartialFailure() = runBlocking {
        val calls = mutableListOf<Pair<VehicleMode, Int>>()
        val trainVehicle = Vehicle("t1", "trip-t1", VehicleMode.TRAIN, -33.88, 151.20, 1000L, source = "sydneytrains")
        val partialResult = fetchDiagramVehicles { mode, limit ->
            synchronized(calls) { calls += mode to limit }
            if (mode == VehicleMode.TRAIN) {
                VehicleSnapshot(listOf(trainVehicle), fetchedAt = 1000L)
            } else {
                throw SocketTimeoutException("metro down")
            }
        }
        assertTrue(partialResult.isSuccess)
        val snap = partialResult.getOrThrow()
        assertEquals(listOf(trainVehicle), snap.vehicles)
        assertEquals(listOf("metro"), snap.unavailableFeeds)
        assertTrue(calls.contains(VehicleMode.TRAIN to 200))
        assertTrue(calls.contains(VehicleMode.METRO to 50))
    }

    @Test fun m18ViewportFocusPreservesPreFocusViewportAndClearsOnStationChange() {
        val overview = MapViewport(-33.90, -33.84, 151.18, 151.24, zoom = 12.0)
        val zoomedIn = MapViewport(-33.88, -33.87, 151.20, 151.21, zoom = 14.5)
        val vehicle = Vehicle("v1", "t1", VehicleMode.TRAIN, -33.875, 151.205, 1000L)

        val initial = ViewportFocusState(mapViewport = overview)
        val focused = initial.onFocusVehicle(vehicle)
        assertEquals(overview, focused.preFocusViewport)

        // Camera idle while focused must NOT overwrite mapViewport
        val afterPanWhileFocused = focused.onCameraIdle(zoomedIn)
        assertEquals(overview, afterPanWhileFocused.mapViewport)

        // Clearing focus restores preFocusViewport
        val cleared = afterPanWhileFocused.onClearFocus()
        assertNull(cleared.focusedVehicle)
        assertEquals(overview, cleared.mapViewport)

        // Changing station clears mapViewport so map recenters
        val afterStationChange = cleared.onStationChanged()
        assertNull(afterStationChange.mapViewport)
        assertNull(afterStationChange.preFocusViewport)
    }

    @Test fun m22AndM23ShouldAutoSelectNearbyRejectsApproximateOrStaleFixes() {
        val freshPrecise = NearbyLocationResult(-33.88, 151.20, accuracyMeters = 20f, ageMs = 15_000L, isApproximate = false)
        val stalePrecise = freshPrecise.copy(ageMs = 65_000L)
        val freshApprox = freshPrecise.copy(isApproximate = true, accuracyMeters = 500f)

        assertTrue(shouldAutoSelectNearby(freshPrecise))
        assertFalse(shouldAutoSelectNearby(stalePrecise))
        assertFalse(shouldAutoSelectNearby(freshApprox))
    }

    @Test fun m26AlertsForSavedTripsRespectsToggleAndMatchesLinesAndCommutes() {
        val t3Alert = ServiceAlert("a1", "T3 delays", "Minor delays", "minor", listOf("T3 Liverpool & Inner West"))
        val l1Alert = ServiceAlert("a2", "L1 light rail", "Track work", "info", listOf("L1 Dulwich Hill Line"))
        val busAlert = ServiceAlert("a3", "Route 333", "Detour", "info", listOf("333"))
        val t8Alert = ServiceAlert("a4", "T8 delays", "Signal fault", "major", listOf("T8"))

        val favT3 = Journey("j1", "T3", "Central", VehicleMode.TRAIN, emptyList())
        val trainCommute = SavedCommute(
            id = "c1",
            label = "Sefton to Central",
            origin = Stop("216210", "Sefton Station", mode = VehicleMode.TRAIN, modes = listOf(VehicleMode.TRAIN)),
            destination = Stop("200060", "Central Station", mode = VehicleMode.TRAIN, modes = listOf(VehicleMode.TRAIN, VehicleMode.BUS)),
        )

        // Disabled -> empty
        assertTrue(alertsForSavedTrips(listOf(t3Alert, l1Alert), listOf(favT3), listOf(trainCommute), notificationsEnabled = false).isEmpty())

        // Favorite T3 only -> matches T3 only
        val favMatches = alertsForSavedTrips(listOf(t3Alert, l1Alert, t8Alert), listOf(favT3), emptyList(), notificationsEnabled = true)
        assertEquals(listOf("a1"), favMatches.map { it.id })

        // Train commute Sefton -> Central -> matches train alerts (T3, T8), not L1 or bus 333
        val commuteMatches = alertsForSavedTrips(listOf(t3Alert, l1Alert, busAlert, t8Alert), emptyList(), listOf(trainCommute), notificationsEnabled = true)
        assertEquals(listOf("a1", "a4"), commuteMatches.map { it.id })
    }

    @Test fun l5OverviewSelectedVehicleReturnsNullWithoutFocusOrSelection() {
        val v1 = Vehicle("v1", "t1", VehicleMode.TRAIN, -33.88, 151.20, observedAt = 1_000_000L, source = "sydneytrains")
        assertNull(
            resolveSelectedVehicle(
                trackedJourney = null,
                focusedVehicle = null,
                selectedVehicleId = null,
                vehicles = listOf(v1),
                filter = VehicleMode.TRAIN,
                nowMs = 1_001_000L,
            ),
        )
        assertNull(
            resolveSelectedVehicle(
                trackedJourney = null,
                focusedVehicle = null,
                selectedVehicleId = "sydneytrains:nonexistent",
                vehicles = listOf(v1),
                filter = VehicleMode.TRAIN,
                nowMs = 1_001_000L,
            ),
        )
        assertEquals(
            v1,
            resolveSelectedVehicle(
                trackedJourney = null,
                focusedVehicle = null,
                selectedVehicleId = "sydneytrains:v1",
                vehicles = listOf(v1),
                filter = VehicleMode.TRAIN,
                nowMs = 1_001_000L,
            ),
        )
    }
}
