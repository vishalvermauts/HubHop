package com.nextsignal.transit

/** Explicit, visibly demo-only examples for first launch and offline previews. */
object SignalDemo {
    private val t3SeftonToCentral = listOf(
        "Sefton", "Regents Park", "Berala", "Lidcombe", "Flemington", "Homebush",
        "Strathfield", "Burwood", "Croydon", "Ashfield", "Summer Hill", "Lewisham",
        "Petersham", "Stanmore", "Newtown", "Macdonaldtown", "Redfern", "Central",
    )

    private val t1Stops = listOf(
        "Central", "Redfern", "Strathfield", "Lidcombe", "Auburn", "Granville", "Parramatta", "Westmead", "Blacktown",
    )

    private val busStops = listOf("Broadway", "Leichhardt", "Abbotsford")

    fun stops(query: String): List<Stop> {
        val all = listOf(
            Stop("200060", "Central", -33.8830, 151.2068),
            Stop("200020", "Redfern", -33.8912, 151.1980),
            Stop("216210", "Sefton", -33.8852, 151.0105),
            Stop("10101210", "Regents Park", -33.8835, 151.0260),
            Stop("10101205", "Lidcombe", -33.8640, 151.0444),
            Stop("10101300", "Strathfield", -33.8710, 151.0940),
            Stop("215020", "Parramatta", -33.8170, 151.0040),
            Stop("NSW:438X:Broadway", "Broadway", -33.8835, 151.1930),
        )
        return if (query.isBlank()) all else all.filter { it.id == query || it.name.contains(query, ignoreCase = true) }
    }

    fun departures(station: String): List<Journey> {
        val origin = stops(station).firstOrNull() ?: Stop(station, station)
        val starts = when {
            origin.name.equals("Sefton", ignoreCase = true) -> t3SeftonToCentral
            origin.name.equals("Redfern", ignoreCase = true) -> listOf("Redfern", "Central", "Town Hall", "Wynyard")
            origin.name.equals("Strathfield", ignoreCase = true) -> listOf("Strathfield", "Homebush", "Lidcombe", "Parramatta")
            else -> listOf("Central", "Redfern", "Strathfield", "Parramatta")
        }
        val finish = starts.last()
        val trainDepartures = listOf(
            Journey(
                id = "demo-${origin.name}-t3-${finish}", line = "T3", destination = finish, mode = VehicleMode.TRAIN,
                calls = calls(starts, 0), platform = "18", status = "Demo · Live sample", departure = "08:42", expected = "08:45", source = "sample",
            ),
            Journey(
                id = "demo-${origin.name}-t9", line = "T9", destination = "Hornsby", mode = VehicleMode.TRAIN,
                calls = calls(listOf(origin.name, "Town Hall", "Central", "Chatswood", "Hornsby"), 6),
                platform = "16", status = "Demo · Scheduled", departure = "08:48", expected = "08:48", source = "sample",
            ),
        )
        if (origin.name.equals("Central", ignoreCase = true)) {
            return trainDepartures + Journey(
                id = "demo-central-438x",
                line = "438X",
                destination = "Abbotsford",
                mode = VehicleMode.BUS,
                calls = calls(busStops, 4),
                status = "Demo · Scheduled",
                departure = "08:51",
                expected = "08:51",
                serviceDate = "2026-12-28",
                source = "sample",
            )
        }
        return trainDepartures
    }

    fun journeys(from: String, to: String): List<Journey> {
        val fromName = normalizeStop(from)
        val toName = normalizeStop(to)
        val seftonTrip = fromName.equals("Sefton", ignoreCase = true) || toName.equals("Sefton", ignoreCase = true)
        val line = if (seftonTrip) "T3" else "T1"
        val route = if (seftonTrip) {
            if (fromName.equals("Sefton", ignoreCase = true)) t3SeftonToCentral else t3SeftonToCentral.reversed()
        } else {
            if (fromName.equals("Parramatta", ignoreCase = true) || fromName.equals("Blacktown", ignoreCase = true)) t1Stops.reversed() else t1Stops
        }
        val section = sliceRoute(route, fromName, toName)
        val status = if (seftonTrip) "Demo · T3" else "Demo · T1"
        val tripId = when {
            seftonTrip && fromName.equals("Sefton", ignoreCase = true) -> "demo-t3-sefton-central"
            seftonTrip -> "demo-t3-central-sefton"
            fromName.equals("Parramatta", ignoreCase = true) || fromName.equals("Blacktown", ignoreCase = true) -> "demo-t1-parramatta-central"
            else -> "demo-t1-central-parramatta"
        }
        return listOf(
            Journey(
                id = tripId,
                line = line,
                destination = toName,
                mode = VehicleMode.TRAIN,
                calls = calls(section, 0),
                platform = if (fromName == "Central") "18" else null,
                status = status,
                departure = "08:42",
                expected = "08:45",
                serviceDate = "2026-12-28",
                source = "sample",
            ),
        )
    }

    fun vehicles(): VehicleSnapshot {
        val now = System.currentTimeMillis()
        return VehicleSnapshot(
            vehicles = listOf(
                Vehicle("demo-train-t3", "demo-t3-sefton-central", VehicleMode.TRAIN, -33.8835, 151.0260, now - 12_000, currentStatus = "Last reported · sample", serviceDate = "2026-12-28", source = "sample"),
                Vehicle("demo-train-t3-reverse", "demo-t3-central-sefton", VehicleMode.TRAIN, -33.8835, 151.0260, now - 12_000, currentStatus = "Last reported · sample", serviceDate = "2026-12-28", source = "sample"),
                Vehicle("demo-train-t1", "demo-t1-central-parramatta", VehicleMode.TRAIN, -33.8872, 151.2034, now - 10_000, currentStatus = "Last reported · sample", serviceDate = "2026-12-28", source = "sample"),
                Vehicle("demo-train-t1-reverse", "demo-t1-parramatta-central", VehicleMode.TRAIN, -33.8872, 151.2034, now - 10_000, currentStatus = "Last reported · sample", serviceDate = "2026-12-28", source = "sample"),
                Vehicle("demo-bus-438x", "demo-438x-broadway-abbotsford", VehicleMode.BUS, -33.8835, 151.1930, now - 48_000, currentStatus = "Last seen · sample", serviceDate = "2026-12-28", source = "sample"),
            ),
            fetchedAt = now,
        )
    }

    fun timetable(station: String, date: String): Timetable {
        val origin = stops(station).firstOrNull() ?: Stop(station, station)
        return Timetable(origin, date, departures(origin.name), System.currentTimeMillis())
    }

    private fun calls(names: List<String>, startMinute: Int): List<Call> = names.mapIndexed { index, name ->
        val stop = stops(name).firstOrNull() ?: Stop("demo-${name.lowercase().replace(' ', '-')}", name)
        val totalMinutes = 42 + startMinute + index * 3
        Call(stop, String.format(java.util.Locale.ROOT, "%02d:%02d", 8 + totalMinutes / 60, totalMinutes % 60))
    }

    private fun sliceRoute(route: List<String>, from: String, to: String): List<String> {
        val fromIndex = route.indexOfFirst { it.equals(from, ignoreCase = true) }.takeIf { it >= 0 } ?: 0
        val toIndex = route.indexOfFirst { it.equals(to, ignoreCase = true) }.takeIf { it >= 0 }
            ?: (route.lastIndex.takeIf { it > fromIndex } ?: fromIndex)
        return if (fromIndex <= toIndex) route.subList(fromIndex, toIndex + 1) else route.subList(toIndex, fromIndex + 1).reversed()
    }

    private fun normalizeStop(value: String): String {
        val cleaned = value.substringBefore(',').removeSuffix(" Station").trim().ifBlank { value.trim() }
        return when (cleaned) {
            "10101100", "200060" -> "Central"
            "10102118", "10101218" -> "Sefton"
            "200020" -> "Redfern"
            "10101217", "10101350" -> "Parramatta"
            "10101210" -> "Regents Park"
            "10101205" -> "Lidcombe"
            "10101300" -> "Strathfield"
            else -> cleaned
        }
    }
}
