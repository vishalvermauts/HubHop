package com.nextsignal.transit

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
                    JSONObject().put("modes", JSONArray(listOf(2, 5)))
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
}
