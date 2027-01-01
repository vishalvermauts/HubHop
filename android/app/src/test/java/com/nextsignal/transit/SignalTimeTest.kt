package com.nextsignal.transit

import org.junit.Assert.assertEquals
import org.junit.Test

class SignalTimeTest {
    @Test fun usesSydneyWallClockAndDaylightSaving() {
        assertEquals("06:23", riderTime("2026-12-28T19:23:00Z"))
        assertEquals("05:23", riderTime("2026-06-28T19:23:00Z"))
        assertEquals("6:23 AM", riderTime("2026-12-28T19:23:00Z", twelveHour = true))
    }

    @Test fun acceptsSampleClockTimesAndHandlesMissingValues() {
        assertEquals("08:39", riderTime("08:39"))
        assertEquals("—", riderTime(null))
        assertEquals("—", riderTime("invalid"))
    }

    @Test fun countdownDistinguishesUpcomingAndPassedDepartures() {
        val event = "2026-12-28T19:23:00Z"
        val now = java.time.Instant.parse(event).toEpochMilli()
        assertEquals("Departs in 3 min", departureCountdown(event, now - 121_000))
        assertEquals("Due now", departureCountdown(event, now + 5_000))
        assertEquals("Departed", departureCountdown(event, now + 61_000))
    }
}
