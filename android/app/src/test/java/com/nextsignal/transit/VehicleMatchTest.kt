package com.nextsignal.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VehicleMatchTest {
    private val journey = Journey(
        id = "123-current",
        line = "T3",
        destination = "Central",
        mode = VehicleMode.TRAIN,
        calls = emptyList(),
        source = "sydneytrains",
        serviceDate = "2026-12-28"
    )
    private val exact = Vehicle(
        id = "vehicle-1", tripId = journey.id, mode = journey.mode,
        lat = -33.8835, lon = 151.026, observedAt = 1_798_406_400_000L,
        source = journey.source, serviceDate = journey.serviceDate
    )

    @Test fun selectsTheExactTripWithinTheSameFeedAndServiceDate() {
        val candidates = listOf(
            exact.copy(id = "other-trip", tripId = "123-other"),
            exact.copy(id = "other-feed", source = "metro"),
            exact.copy(id = "other-day", serviceDate = "2026-12-27"),
            exact
        )
        assertEquals(exact, matchingVehicle(journey, candidates))
    }

    @Test fun leavesAmbiguousOrMissingPositionsUnmatched() {
        assertNull(matchingVehicle(journey, listOf(exact.copy(tripId = "123-other"))))
        assertNull(matchingVehicle(journey, listOf(exact, exact.copy(id = "vehicle-2"))))
    }

    @Test fun acceptsAnUndatedReportOnlyWithinTheExactTripsTimeWindow() {
        val trip = journey.copy(departure = "2026-12-28T19:04:36Z")
        val report = exact.copy(serviceDate = null, observedAt = java.time.Instant.parse("2026-12-28T19:30:00Z").toEpochMilli())
        assertEquals(report, matchingVehicle(trip, listOf(report)))
        assertNull(matchingVehicle(trip, listOf(report.copy(observedAt = null))))
        assertNull(matchingVehicle(trip, listOf(report.copy(observedAt = report.observedAt!! + 86_400_000))))
    }
}
