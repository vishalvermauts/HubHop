package com.nextsignal.transit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalMapLogicTest {

    @Test
    fun `validStopPointsWithCalls preserves original indices and calls when middle stop lacks coordinates`() {
        val callA = Call(stop = Stop(id = "A", name = "Stop A", lat = -33.88, lon = 151.20), line = "T3")
        val callB = Call(stop = Stop(id = "B", name = "Stop B No Coords", lat = null, lon = null), line = "T2")
        val callC = Call(stop = Stop(id = "C", name = "Stop C", lat = -33.86, lon = 151.21), line = "T1")

        val points = validStopPointsWithCalls(listOf(callA, callB, callC))

        assertEquals(2, points.size)
        assertEquals("A", points[0].call.stop.id)
        assertEquals(0, points[0].originalIndex)
        assertEquals("T3", points[0].call.line)

        // A3: marker 1 must carry Stop C's details and original index 2, not Stop B's
        assertEquals("C", points[1].call.stop.id)
        assertEquals("Stop C", points[1].call.stop.name)
        assertEquals("T1", points[1].call.line)
        assertEquals(2, points[1].originalIndex)
    }

    @Test
    fun `validStopPointsWithCalls drops non-finite and out-of-range coordinates`() {
        val calls = listOf(
            Call(stop = Stop(id = "nan", name = "NaN Stop", lat = Double.NaN, lon = 151.20)),
            Call(stop = Stop(id = "oob", name = "OOB Stop", lat = -95.0, lon = 151.20)),
            Call(stop = Stop(id = "ok", name = "Valid Stop", lat = -33.88, lon = 151.20)),
        )
        val points = validStopPointsWithCalls(calls)
        assertEquals(1, points.size)
        assertEquals("ok", points[0].call.stop.id)
        assertEquals(2, points[0].originalIndex)
    }

    @Test
    fun `isVehicleFresh and ageText respect supplied ticking nowMs`() {
        val t0 = 1_700_000_000_000L
        assertTrue(isVehicleFresh(observedAt = t0 - 30_000L, nowMs = t0))
        assertTrue(isVehicleFresh(observedAt = t0 - 90_000L, nowMs = t0))
        assertFalse(isVehicleFresh(observedAt = t0 - 91_000L, nowMs = t0))
        assertFalse(isVehicleFresh(observedAt = null, nowMs = t0))

        assertEquals("12s", ageText(epoch = t0 - 12_000L, nowMs = t0))
        assertEquals("3m", ageText(epoch = t0 - 185_000L, nowMs = t0))
        assertEquals("2h", ageText(epoch = t0 - 7_200_000L, nowMs = t0))
    }

    @Test
    fun `corridorApproachStatus distinguishes fresh Approaching Live from stale Last seen`() {
        val calls = listOf(
            Call(stop = Stop(id = "216210", name = "Sefton Station", lat = -33.8852, lon = 151.0105)),
            Call(stop = Stop(id = "200060", name = "Central Station", lat = -33.8830, lon = 151.2068)),
        )
        val vehicle = Vehicle(
            id = "v1",
            tripId = "t1",
            mode = VehicleMode.TRAIN,
            label = "T3",
            lat = -33.924,
            lon = 150.927,
            observedAt = 1_700_000_000_000L,
            locationLabel = "Liverpool",
        )

        val liveStatus = corridorApproachStatus(vehicle, calls, activeIdx = null, fresh = true)
        assertNotNull(liveStatus)
        assertEquals("Approaching", liveStatus!!.badgeLabel)
        assertEquals("Live", liveStatus.footerLabel)
        assertTrue(liveStatus.isLive)

        val staleStatus = corridorApproachStatus(vehicle, calls, activeIdx = null, fresh = false)
        assertNotNull(staleStatus)
        assertEquals("Last seen", staleStatus!!.badgeLabel)
        assertEquals("Position stale", staleStatus.footerLabel)
        assertFalse(staleStatus.isLive)

        assertNull(corridorApproachStatus(vehicle, calls, activeIdx = 0, fresh = true))
        assertNull(corridorApproachStatus(null, calls, activeIdx = null, fresh = true))
    }

    @Test
    fun `formatUnavailableFeedsNotice and isModeAffectedByFeeds map lightrail_iw clearly`() {
        val notice = formatUnavailableFeedsNotice(listOf("lightrail_iw"))
        assertEquals("L1 Inner West live positions are currently unavailable", notice)
        assertTrue(isModeAffectedByFeeds(VehicleMode.LIGHT_RAIL, listOf("lightrail_iw")))
        assertFalse(isModeAffectedByFeeds(VehicleMode.TRAIN, listOf("lightrail_iw")))
        assertNull(formatUnavailableFeedsNotice(emptyList()))
    }

    @Test
    fun `computeSegmentFraction uses real elapsed time and live GPS projection`() {
        val calls = listOf(
            Call(stop = Stop(id = "A", name = "Sefton", lat = -33.8852, lon = 151.0105), time = "2027-01-01T06:00:00Z"),
            Call(stop = Stop(id = "B", name = "Regents Park", lat = -33.8842, lon = 151.0255), time = "2027-01-01T06:04:00Z"),
        )
        val t0 = parseStopEpoch("2027-01-01T06:00:00Z")!!
        // At 1 min of 4 min trip -> 0.25
        val quarter = computeSegmentFraction(calls, 0, vehicle = null, nowMs = t0 + 60_000L)
        assertNotNull(quarter)
        assertEquals(0.25f, quarter!!, 0.01f)
        // Before departure -> 0.0, after arrival -> 1.0
        assertEquals(0f, computeSegmentFraction(calls, 0, vehicle = null, nowMs = t0 - 30_000L)!!, 0.001f)
        assertEquals(1f, computeSegmentFraction(calls, 0, vehicle = null, nowMs = t0 + 300_000L)!!, 0.001f)
        // GPS halfway between A and B -> ~0.5
        val midVehicle = Vehicle(
            id = "v1", tripId = "t1", mode = VehicleMode.TRAIN,
            lat = -33.8847, lon = 151.0180, observedAt = t0 + 60_000L,
        )
        val gpsMid = computeSegmentFraction(calls, 0, vehicle = midVehicle, nowMs = t0 + 60_000L)
        assertEquals(0.5f, gpsMid!!, 0.05f)
    }

    @Test
    fun `sliceTrackSegment follows curved rail points instead of straight chord`() {
        val curvedTrack = listOf(
            -33.8850 to 151.0100,
            -33.8830 to 151.0150, // curve north
            -33.8825 to 151.0200, // apex of curve
            -33.8850 to 151.0250,
        )
        val sliced = sliceTrackSegment(curvedTrack, -33.8850, 151.0100, -33.8850, 151.0250)
        assertEquals(4, sliced.size)
        assertEquals(-33.8825, sliced[2].first, 0.0001)
    }

    @Test
    fun `snapToTrack and interpolateAlongTrack keep vehicle on rail with bearing`() {
        val track = listOf(
            -33.8900 to 151.0000,
            -33.8800 to 151.0000, // straight north (bearing ~0 deg)
            -33.8800 to 151.0100, // turn east (bearing ~90 deg)
        )
        // Slight lateral offset (~45m east of north leg) snaps back onto track
        val snapped = snapToTrack(track, -33.8850, 151.0005, maxSnapMeters = 250.0)
        assertNotNull(snapped)
        assertEquals(151.0000, snapped!!.lon, 0.0001)
        assertEquals(0.0, snapped.bearingDeg, 2.0)

        // Halfway along L-shaped track lands right at the corner
        val mid = interpolateAlongTrack(track, -33.8900, 151.0000, -33.8800, 151.0100, 0.55f)
        assertTrue(mid.bearingDeg in 80.0..100.0)
    }

    @Test
    fun `inferTransferLegMode maps bus transfers to Stand and bus color`() {
        assertEquals("bus", inferTransferLegMode("90T4", "train"))
        assertEquals("bus", inferTransferLegMode("81SC", "train"))
        assertEquals("bus", inferTransferLegMode("M90", "train"))
        assertEquals("bus", inferTransferLegMode("333", "train"))
        assertEquals("bus", inferTransferLegMode("N50", "train"))
        assertEquals("train", inferTransferLegMode("T1", "train"))
        assertEquals("metro", inferTransferLegMode("M1", "train"))
        assertEquals("ferry", inferTransferLegMode("F1", "train"))

        assertEquals("Stand C", formatPlatform("C", inferTransferLegMode("90T4", "train")))
        assertEquals("Stand G", formatPlatform("G", inferTransferLegMode("M90", "train")))
        assertEquals("Stand A", formatPlatform("A", inferTransferLegMode("333", "train")))
        assertEquals("Platform 11", formatPlatform("11", inferTransferLegMode("BMT", "train")))
    }
}
