package com.nextsignal.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class VehicleMatchTest {
    private val journey = Journey(
        id = "123-current",
        line = "T3",
        destination = "Central",
        mode = VehicleMode.TRAIN,
        calls = emptyList(),
        source = "sydneytrains",
        serviceDate = "2026-12-28",
    )
    private val exact = Vehicle(
        id = "vehicle-1",
        tripId = journey.id,
        mode = journey.mode,
        lat = -33.8835,
        lon = 151.026,
        observedAt = 1_798_406_400_000L,
        source = journey.source,
        serviceDate = journey.serviceDate,
    )

    @Test fun selectsTheExactTripWithinTheSameFeedAndServiceDate() {
        val candidates = listOf(
            exact.copy(id = "other-trip", tripId = "123-other"),
            exact.copy(id = "other-feed", source = "metro"),
            exact.copy(id = "other-day", serviceDate = "2026-12-27"),
            exact,
        )
        assertEquals(exact, matchingVehicle(journey, candidates))
    }

    @Test fun leavesAmbiguousOrMissingPositionsUnmatched() {
        assertNull(matchingVehicle(journey, listOf(exact.copy(tripId = "123-other"))))
        assertNull(matchingVehicle(journey, listOf(exact, exact.copy(id = "vehicle-2"))))
    }

    @Test fun acceptsAnUndatedReportOnlyWithinTheExactTripsTimeWindow() {
        val trip = journey.copy(departure = "2026-12-28T19:04:36Z")
        val report = exact.copy(serviceDate = null, observedAt = Instant.parse("2026-12-28T19:30:00Z").toEpochMilli())
        assertEquals(report, matchingVehicle(trip, listOf(report)))
        assertNull(matchingVehicle(trip, listOf(report.copy(observedAt = null))))
        assertNull(matchingVehicle(trip, listOf(report.copy(observedAt = report.observedAt!! + 86_400_000))))
    }

    @Test fun multiLegActiveTransitLegAndMatchingVehicleAdvanceFromLeg1ToLeg2() {
        val leg1Dep = "2027-01-01T02:40:00Z" // 13:40 AEDT
        val leg1Arr = "2027-01-01T02:50:00Z" // 13:50 AEDT
        val leg2Dep = "2027-01-01T02:54:00Z" // 13:54 AEDT
        val leg2Arr = "2027-01-01T03:15:00Z" // 14:15 AEDT

        val multiLeg = Journey(
            id = "leg1-trip",
            line = "T3",
            destination = "Central",
            mode = VehicleMode.TRAIN,
            calls = emptyList(),
            departure = leg1Dep,
            arrival = leg2Arr,
            source = "sydneytrains",
            serviceDate = "2027-01-01",
            legs = listOf(
                JourneyLeg(
                    mode = "train",
                    line = "T3",
                    from = "Sefton",
                    to = "Lidcombe",
                    departure = leg1Dep,
                    arrival = leg1Arr,
                    tripId = "leg1-trip",
                    source = "sydneytrains",
                    serviceDate = "2027-01-01",
                ),
                JourneyLeg(
                    mode = "walk",
                    line = "Walk",
                    from = "Lidcombe Platform 1",
                    to = "Lidcombe Platform 2",
                    departure = leg1Arr,
                    arrival = leg2Dep,
                ),
                JourneyLeg(
                    mode = "train",
                    line = "T1",
                    from = "Lidcombe",
                    to = "Central",
                    departure = leg2Dep,
                    arrival = leg2Arr,
                    tripId = "leg2-trip",
                    source = "sydneytrains",
                    serviceDate = "2027-01-01",
                ),
            ),
        )

        val leg1Vehicle = Vehicle(
            id = "v-t3",
            tripId = "leg1-trip",
            mode = VehicleMode.TRAIN,
            lat = -33.88,
            lon = 151.02,
            observedAt = Instant.parse("2027-01-01T02:45:00Z").toEpochMilli(),
            source = "sydneytrains",
            serviceDate = "2027-01-01",
        )
        val leg2Vehicle = Vehicle(
            id = "v-t1",
            tripId = "leg2-trip",
            mode = VehicleMode.TRAIN,
            lat = -33.86,
            lon = 151.05,
            observedAt = Instant.parse("2027-01-01T02:55:00Z").toEpochMilli(),
            source = "sydneytrains",
            serviceDate = "2027-01-01",
        )

        // Mid-leg 1 -> selects leg 1 and matches T3 vehicle
        val midLeg1Ms = Instant.parse("2027-01-01T02:45:00Z").toEpochMilli()
        assertEquals("leg1-trip", activeTransitLeg(multiLeg, midLeg1Ms)?.tripId)
        assertEquals(leg1Vehicle, matchingVehicle(multiLeg, listOf(leg1Vehicle, leg2Vehicle), midLeg1Ms))

        // During transfer after leg 1 arrival -> advances to leg 2 and matches T1 vehicle
        val transferMs = Instant.parse("2027-01-01T02:51:00Z").toEpochMilli()
        assertEquals("leg2-trip", activeTransitLeg(multiLeg, transferMs)?.tripId)
        assertEquals(leg2Vehicle, matchingVehicle(multiLeg, listOf(leg1Vehicle, leg2Vehicle), transferMs))

        // If leg 2 lacks a tripId, never fall back to leg 1's vehicle
        val missingLeg2TripId = multiLeg.copy(
            legs = multiLeg.legs.map { leg ->
                if (leg.tripId == "leg2-trip") leg.copy(tripId = null) else leg
            },
        )
        assertNull(matchingVehicle(missingLeg2TripId, listOf(leg1Vehicle, leg2Vehicle), transferMs))
    }

    @Test fun m14PostMidnightServiceMatchesPreviousServiceDateWithinTripWindowAndRejectsDaytimeMismatch() {
        // 00:10 AEDT on 2026-12-29 (+11:00) -> trip started before midnight on 2026-12-28
        val postMidnightTrip = Journey(
            id = "night-bus-1",
            line = "N81",
            destination = "Parramatta",
            mode = VehicleMode.BUS,
            calls = emptyList(),
            departure = "2026-12-29T00:10:00+11:00",
            arrival = "2026-12-29T01:05:00+11:00",
            source = "buses",
            serviceDate = "2026-12-29",
        )
        val prevDayVehicle = Vehicle(
            id = "bus-1",
            tripId = "night-bus-1",
            mode = VehicleMode.BUS,
            lat = -33.87,
            lon = 151.10,
            observedAt = Instant.parse("2026-12-29T00:15:00+11:00").toEpochMilli(),
            source = "buses",
            serviceDate = "2026-12-28",
        )
        assertEquals(prevDayVehicle, matchingVehicle(postMidnightTrip, listOf(prevDayVehicle)))

        // Same previous-day serviceDate but observedAt 24h later (outside trip window) -> rejected
        val stalePrevDayVehicle = prevDayVehicle.copy(
            observedAt = Instant.parse("2026-12-30T00:15:00+11:00").toEpochMilli(),
        )
        assertNull(matchingVehicle(postMidnightTrip, listOf(stalePrevDayVehicle)))

        // Daytime departure (14:10 AEDT) with previous-day serviceDate -> rejected
        val daytimeTrip = postMidnightTrip.copy(
            departure = "2026-12-29T14:10:00+11:00",
            arrival = "2026-12-29T15:05:00+11:00",
        )
        val daytimePrevVehicle = prevDayVehicle.copy(
            observedAt = Instant.parse("2026-12-29T14:15:00+11:00").toEpochMilli(),
        )
        assertNull(matchingVehicle(daytimeTrip, listOf(daytimePrevVehicle)))
    }
}
