package com.nextsignal.transit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Instant

class SignalParsingTest {
    @Test fun parseStopReadsEpsg4326LatLonAndRejectsMgaCoords() {
        val wgs84 = JSONObject()
            .put("id", "200060")
            .put("name", "Central Station, Sydney")
            .put("coord", JSONArray(listOf(-33.8830, 151.2068)))
        val parsed = parseStopJson(wgs84)
        assertNotNull(parsed)
        assertEquals(-33.8830, parsed!!.lat!!, 0.0001)
        assertEquals(151.2068, parsed.lon!!, 0.0001)

        val mga = JSONObject()
            .put("id", "200060")
            .put("name", "Central Station")
            .put("coord", JSONArray(listOf(3754769.0, 4889624.0)))
        val parsedMga = parseStopJson(mga)
        assertNotNull(parsedMga)
        assertNull(parsedMga!!.lat)
        assertNull(parsedMga.lon)
    }

    @Test fun parseStopParsesStringAndNumericModesAndAssignedStops() {
        val nearbyWharf = JSONObject()
            .put("id", "10102027")
            .put("name", "Manly Wharf")
            .put("lat", -33.8007)
            .put("lon", 151.2850)
            .put("mode", "ferry")
            .put("modes", JSONArray(listOf("ferry", "bus")))
            .put("distanceMeters", 120)
            .put("isHub", true)
        val wharf = parseStopJson(nearbyWharf)!!
        assertEquals(VehicleMode.FERRY, wharf.mode)
        assertEquals(listOf(VehicleMode.FERRY, VehicleMode.BUS), wharf.modes)
        assertEquals(120, wharf.distanceMeters)
        assertTrue(wharf.isHub)

        val stopFinderMetro = JSONObject()
            .put("id", "206020")
            .put("name", "Victoria Cross Station")
            .put("coord", JSONArray(listOf(-33.8375, 151.2073)))
            .put(
                "assignedStops",
                JSONArray().put(
                    JSONObject().put("modes", JSONArray(listOf(2, 5))),
                ),
            )
        val metro = parseStopJson(stopFinderMetro)!!
        assertEquals(VehicleMode.METRO, metro.mode)
        assertEquals(listOf(VehicleMode.METRO, VehicleMode.BUS), metro.modes)
        assertTrue(metro.isHub)

        val lightRail = JSONObject()
            .put("id", "200044")
            .put("name", "Town Hall Light Rail")
            .put("productClasses", JSONArray(listOf(4)))
        assertEquals(VehicleMode.LIGHT_RAIL, parseStopJson(lightRail)!!.mode)
    }

    @Test fun parseStopInfersModeFromDisassembledNameAndNeverLeaksRawIdAsName() {
        val inferred = parseStopJson(
            JSONObject()
                .put("id", "10102027")
                .put("disassembledName", "Circular Quay Wharf 4"),
        )!!
        assertEquals(VehicleMode.FERRY, inferred.mode)
        assertEquals("Circular Quay Wharf 4", inferred.name)

        val rawIdOnly = parseStopJson(JSONObject().put("id", "200060"))!!
        assertEquals("200060", rawIdOnly.id)
        assertEquals("Transit Stop", rawIdOnly.name)

        val rawTokenName = parseStopJson(JSONObject().put("id", "200060").put("name", ".ES0.90 Loc"))!!
        assertEquals("Transit Stop", rawTokenName.name)
    }

    @Test fun sanitizeRiderTextRejectsRawTfnswTokensAndKeepsValidLabels() {
        val badTokens = listOf(
            "Unit 5075",
            "tripId12345",
            ".ES0.90 Loc",
            "Hornsby.HBY Car Sdgs Exit Loc",
            "Wollongong.KA45.2 DIST Exit Loc",
            "nsw:12345",
            "sj2-9102",
        )
        badTokens.forEach { token ->
            assertTrue("Expected raw token for $token", isRawTfnswToken(token))
            assertEquals("", sanitizeRiderText(token))
        }

        val goodLabels = listOf(
            "Central Station, Sydney",
            "Platform 18",
            "Stand B",
            "Wharf 3",
            "Near Wynyard",
        )
        goodLabels.forEach { label ->
            assertFalse("Expected clean label for $label", isRawTfnswToken(label))
            assertEquals(label, sanitizeRiderText(label))
        }
    }

    @Test fun runtimeHttpsValidationRejectsCleartextOutsideDebugLocalhost() {
        assertTrue(isAllowedBaseUrl("https://hubhop.vercel.app", isDebug = false))
        assertTrue(isAllowedBaseUrl("https://hubhop.vercel.app", isDebug = true))
        assertFalse(isAllowedBaseUrl("http://hubhop.vercel.app", isDebug = false))
        assertFalse(isAllowedBaseUrl("http://hubhop.vercel.app", isDebug = true))
        assertTrue(isAllowedBaseUrl("http://10.0.2.2:3000", isDebug = true))
        assertTrue(isAllowedBaseUrl("http://127.0.0.1:3000", isDebug = true))
        assertFalse(isAllowedBaseUrl("http://10.0.2.2:3000", isDebug = false))
        assertFalse(isAllowedBaseUrl("http://127.0.0.1:3000", isDebug = false))
    }

    @Test fun journeyAndTimetableSerializationRoundTripPreservesContractFields() {
        val journey = Journey(
            id = "trip-123",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = listOf(
                Call(Stop("216210", "Sefton"), time = "2027-01-01T01:00:00Z", platform = "2", mode = VehicleMode.TRAIN),
                Call(Stop("200060", "Central"), time = "2027-01-01T01:40:00Z", arrivalPlatform = "18", mode = VehicleMode.TRAIN),
            ),
            platform = "2",
            status = "Live",
            departure = "2027-01-01T01:00:00Z",
            expected = "2027-01-01T01:01:00Z",
            serviceDate = "2027-01-01",
            source = "sydneytrains",
            arrival = "2027-01-01T01:40:00Z",
            durationMinutes = 40,
            legs = listOf(
                JourneyLeg(
                    mode = "train",
                    line = "T3",
                    from = "Sefton",
                    to = "Lidcombe",
                    departure = "2027-01-01T01:00:00Z",
                    arrival = "2027-01-01T01:10:00Z",
                    platform = "2",
                    arrivalPlatform = "4",
                    tripId = "leg-1-trip",
                    source = "sydneytrains",
                    serviceDate = "2027-01-01",
                ),
            ),
            destinationStopId = "200060",
        )
        val encodedJourney = encodeJourneyJson(journey)
        val decodedJourney = parseJourneyJson(encodedJourney)!!
        assertEquals("200060", decodedJourney.destinationStopId)
        assertEquals(1, decodedJourney.legs.size)
        val leg = decodedJourney.legs.first()
        assertEquals("2", leg.platform)
        assertEquals("4", leg.arrivalPlatform)
        assertEquals("leg-1-trip", leg.tripId)
        assertEquals("sydneytrains", leg.source)
        assertEquals("2027-01-01", leg.serviceDate)

        val timetable = Timetable(
            station = Stop("216210", "Sefton"),
            date = "2027-01-01",
            journeys = listOf(decodedJourney),
            savedAt = 1_798_765_432_000L,
            completeness = "capped",
            requestedStationId = "2162201",
            requestedTime = "14:00",
            nextTime = "16:25",
        )
        val decodedTimetable = parseTimetableJson(encodeTimetableJson(timetable))
        assertEquals("capped", decodedTimetable.completeness)
        assertEquals("2162201", decodedTimetable.requestedStationId)
        assertEquals("14:00", decodedTimetable.requestedTime)
        assertEquals("16:25", decodedTimetable.nextTime)
        assertEquals(1, decodedTimetable.journeys.size)
    }

    @Test fun parseCallFiltersOutPassingStops() {
        val normal = parseCallJson(
            JSONObject()
                .put("id", "213110")
                .put("name", "Ashfield")
                .put("time", "2027-01-01T03:10:00Z"),
        )
        assertNotNull(normal)

        val passing = parseCallJson(
            JSONObject()
                .put("id", "213010")
                .put("name", "Summer Hill")
                .put("passing", true),
        )
        assertNull(passing)
    }

    @Test fun dedupeCommutesRemovesDuplicateIdsAndStopPairs() {
        val parramatta = Stop("215020", "Parramatta")
        val chatswood = Stop("206710", "Chatswood")
        val sefton = Stop("216210", "Sefton")

        val corrupted = listOf(
            SavedCommute("home-to-work", "Home to Work", sefton, chatswood),
            SavedCommute("work-to-home", "Work to Home", chatswood, sefton),
            SavedCommute("home-to-work", "Home to Work", parramatta, chatswood),
            SavedCommute("custom-id", "Sefton to Chatswood", sefton, chatswood),
        )
        val deduped = dedupeCommutes(corrupted)
        assertEquals(2, deduped.size)
        assertEquals(listOf("home-to-work", "work-to-home"), deduped.map { it.id })
        assertEquals("216210", deduped[0].origin.id)
    }

    @Test fun resolveOnboardedDefaultsFalseOnFreshInstallAndMigratesExistingUsers() {
        assertFalse(resolveOnboarded(hasOnboardedKey = false, storedValue = false, hasExistingUserData = false))
        assertTrue(resolveOnboarded(hasOnboardedKey = false, storedValue = false, hasExistingUserData = true))
        assertFalse(resolveOnboarded(hasOnboardedKey = true, storedValue = false, hasExistingUserData = true))
        assertTrue(resolveOnboarded(hasOnboardedKey = true, storedValue = true, hasExistingUserData = false))
    }

    @Test fun readTimeoutExceedsServerWorstCaseAndCancelledHttpAbortsWithCancellationException() = runBlocking {
        assertEquals(15_000, SignalRepository.READ_TIMEOUT_MS)

        ServerSocket(0).use { server ->
            var acceptedSocket: java.net.Socket? = null
            val acceptJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                acceptedSocket = runCatching { server.accept() }.getOrNull()
            }
            var thrown: Throwable? = null
            val requestJob = launch {
                try {
                    fetchJson(
                        rootUrl = "http://127.0.0.1:${server.localPort}",
                        path = "/api/mobile/journeys",
                        isDebug = true,
                        readTimeoutMs = 15_000,
                    )
                } catch (t: Throwable) {
                    thrown = t
                }
            }
            delay(150)
            val startCancel = System.currentTimeMillis()
            requestJob.cancel()
            requestJob.join()
            val elapsedMs = System.currentTimeMillis() - startCancel
            runCatching { acceptedSocket?.close() }
            acceptJob.cancel()
            assertTrue("Expected quick abort on cancel, took ${elapsedMs}ms", elapsedMs < 3_000L)
            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
        }
    }

    @Test fun boundedVehicleCacheEvictsLruAtEightAndEnforcesAgeAndBboxOverlap() {
        var nowMs = 1_000_000L
        val cache = BoundedVehicleCache(maxEntries = 8, maxStaleAgeMs = 5 * 60_000L, clock = { nowMs })

        val sampleVehicle = Vehicle("v1", "t1", VehicleMode.TRAIN, -33.88, 151.20, observedAt = nowMs)
        for (i in 1..9) {
            cache.put(
                mode = VehicleMode.TRAIN,
                tripId = "trip-$i",
                minLat = null,
                maxLat = null,
                minLon = null,
                maxLon = null,
                snapshot = VehicleSnapshot(listOf(sampleVehicle), fetchedAt = nowMs),
            )
            nowMs += 100L
        }
        assertEquals(8, cache.size())
        assertNull(cache.get(VehicleMode.TRAIN, "trip-1", null, null, null, null))
        assertNotNull(cache.get(VehicleMode.TRAIN, "trip-2", null, null, null, null))

        // Area query bbox overlap and 5-minute expiry
        val sydneyCache = BoundedVehicleCache(maxEntries = 8, maxStaleAgeMs = 5 * 60_000L, clock = { nowMs })
        sydneyCache.put(
            mode = VehicleMode.BUS,
            tripId = null,
            minLat = -33.90,
            maxLat = -33.85,
            minLon = 151.18,
            maxLon = 151.23,
            snapshot = VehicleSnapshot(listOf(sampleVehicle), fetchedAt = nowMs),
        )
        assertNotNull(sydneyCache.get(VehicleMode.BUS, null, -33.89, -33.86, 151.19, 151.22))
        assertNull(sydneyCache.get(VehicleMode.BUS, null, -33.75, -33.70, 150.90, 150.95))

        nowMs += 5 * 60_000L + 1L
        assertNull(sydneyCache.get(VehicleMode.BUS, null, -33.89, -33.86, 151.19, 151.22))
    }

    @Test fun departuresFileCacheEnforces15StationLruAndExpiryAndUpcomingFilter() {
        val tempDir = Files.createTempDirectory("departures_cache_test").toFile()
        try {
            var nowMs = 1_798_765_432_000L
            val cache = DeparturesFileCache(dir = tempDir, maxStations = 15, clock = { nowMs })
            val upcomingIso = Instant.ofEpochMilli(nowMs + 10 * 60_000L).toString()
            val pastIso = Instant.ofEpochMilli(nowMs - 5 * 60_000L).toString()

            fun sampleJourney(id: String, dep: String) = Journey(
                id = id,
                line = "T1",
                destination = "Central",
                mode = VehicleMode.TRAIN,
                calls = emptyList(),
                departure = dep,
                expected = dep,
            )

            for (i in 1..15) {
                cache.put("station-$i", listOf(sampleJourney("j-$i", upcomingIso)), fetchedAt = nowMs)
                nowMs += 10L
            }
            assertEquals(15, cache.fileCount())

            // Touch station-1 via read so station-2 becomes the LRU entry
            val readFirst = cache.get("station-1", maxAgeMs = 30 * 60_000L, nowMs = nowMs)
            assertNotNull(readFirst)
            nowMs += 10L

            // Adding a 16th station must evict station-2 while keeping station-1
            cache.put("station-16", listOf(sampleJourney("j-16", upcomingIso)), fetchedAt = nowMs)
            assertEquals(15, cache.fileCount())
            assertNull(cache.get("station-2", maxAgeMs = 30 * 60_000L, nowMs = nowMs))
            assertNotNull(cache.get("station-1", maxAgeMs = 30 * 60_000L, nowMs = nowMs))

            // Expiry after 30 minutes
            assertNull(cache.get("station-1", maxAgeMs = 30 * 60_000L, nowMs = nowMs + 31 * 60_000L))

            // Upcoming filter drops rows >60s past
            val mixed = listOf(
                sampleJourney("past", pastIso),
                sampleJourney("future", upcomingIso),
                sampleJourney("notime", "").copy(departure = null, expected = null),
            )
            val filtered = filterUpcomingDepartures(mixed, nowMs = 1_798_765_432_000L)
            assertEquals(listOf("future", "notime"), filtered.map { it.id })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test fun legacyCacheKeysToRemoveOnlyTargetsLegacyCacheEntries() {
        val keys = setOf(
            "last_station",
            "home_station",
            "saved_commutes",
            "favorite_journeys",
            "saved_timetables",
            "rider_preferences",
            "departures:200060",
            "departures:216210",
            "last_vehicle_snapshot:TRAIN:",
        )
        val removed = legacyCacheKeysToRemove(keys).toSet()
        assertEquals(
            setOf("departures:200060", "departures:216210", "last_vehicle_snapshot:TRAIN:"),
            removed,
        )
    }

    @Test fun journeyFavoriteKeyDistinguishesTransferVsDirectOptionsWithSameId() {
        val t3Direct = Journey(
            id = "735G.2022.103.64.A.8.94066023",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = emptyList(),
            departure = "2027-01-01T02:47:00Z",
            arrival = "2027-01-01T03:25:00Z",
            legs = listOf(JourneyLeg(mode = "train", line = "T3", from = "Sefton", to = "Central")),
        )
        val t3ThenT1 = t3Direct.copy(
            arrival = "2027-01-01T03:18:00Z",
            legs = listOf(
                JourneyLeg(mode = "train", line = "T3", from = "Sefton", to = "Lidcombe"),
                JourneyLeg(mode = "train", line = "T1", from = "Lidcombe", to = "Central"),
            ),
        )
        assertNotEquals(journeyFavoriteKey(t3Direct), journeyFavoriteKey(t3ThenT1))
    }

    @Test fun nearbyProviderSelectionAndFreshnessAndApproximateMetadataBehaveCorrectly() {
        // M21: API 29 with GPS + Network enabled includes both even when GPS is present
        val api29Providers = selectActiveProviders(
            enabledProviders = setOf("gps", "network"),
            sdkInt = 29,
            hasFine = true,
        )
        assertEquals(listOf("gps", "network"), api29Providers)

        // API 34 with Fused enabled skips redundant Network
        val api34Providers = selectActiveProviders(
            enabledProviders = setOf("gps", "fused", "network"),
            sdkInt = 34,
            hasFine = true,
        )
        assertEquals(listOf("gps", "fused"), api34Providers)

        // Coarse permission omits GPS
        val coarseApi29 = selectActiveProviders(
            enabledProviders = setOf("gps", "network"),
            sdkInt = 29,
            hasFine = false,
        )
        assertEquals(listOf("network"), coarseApi29)

        // M22: Fast-path cache <= 45s & <= 100m; fallback <= 5 min
        val now = 1_798_765_432_000L
        assertTrue(isFastPathCachedFix(LocationFix("gps", -33.88, 151.20, now - 40_000L, 50f), now))
        assertFalse(isFastPathCachedFix(LocationFix("gps", -33.88, 151.20, now - 60_000L, 50f), now))
        assertFalse(isFastPathCachedFix(LocationFix("gps", -33.88, 151.20, now - 10_000L, 120f), now))

        assertTrue(isFallbackCachedFixAllowed(LocationFix("network", -33.88, 151.20, now - 4 * 60_000L, 400f), now))
        assertFalse(isFallbackCachedFixAllowed(LocationFix("network", -33.88, 151.20, now - 6 * 60_000L, 20f), now))

        // M23: Approximate if !hasFine or accuracy > 300f
        val preciseResult = toNearbyLocationResult(-33.88, 151.20, 25f, now - 2_000L, now, hasFine = true)
        assertFalse(preciseResult.isApproximate)
        assertEquals(2_000L, preciseResult.ageMs)
        assertEquals(25f, preciseResult.accuracyMeters, 0.01f)

        val coarseResult = toNearbyLocationResult(-33.88, 151.20, 25f, now - 2_000L, now, hasFine = false)
        assertTrue(coarseResult.isApproximate)

        val wideFineResult = toNearbyLocationResult(-33.88, 151.20, 350f, now - 2_000L, now, hasFine = true)
        assertTrue(wideFineResult.isApproximate)
    }

    @Test fun parseVehicleSnapshotParsesUnavailableFeedsAndDefaults() {
        val payload = JSONObject()
            .put("fetchedAt", 1_798_765_432_000L)
            .put("unavailableFeeds", JSONArray(listOf("lightrail_iw", "lightrail_iw", "buses")))
            .put(
                "vehicles",
                JSONArray().put(
                    JSONObject()
                        .put("id", "v1")
                        .put("tripId", "t1")
                        .put("mode", "train")
                        .put("lat", -33.883)
                        .put("lon", 151.206)
                        .put("observedAt", 1_798_765_430_000L),
                ),
            )
        val snapshot = parseVehicleSnapshotJson(payload)
        assertEquals(1, snapshot.vehicles.size)
        assertEquals(1_798_765_432_000L, snapshot.fetchedAt)
        assertEquals(listOf("lightrail_iw", "buses"), snapshot.unavailableFeeds)
        assertFalse(snapshot.isStaleCache)
        assertNull(snapshot.cacheError)
    }
}
