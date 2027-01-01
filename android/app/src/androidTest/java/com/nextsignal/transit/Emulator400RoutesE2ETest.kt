package com.nextsignal.transit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class Emulator400RoutesE2ETest {

    private val rawTokenRegex = Regex("""(?:^|\s|,)(?:unit\s+\d+[^\s,]*|tripid\b[^\s,]*|\.es\d+[^\s,]*|\b(?:loc|sdgs|dist)\b|nsw:\d+[^\s,]*|sj2-[^\s,]*)""", RegexOption.IGNORE_CASE)

    private fun csv(value: Any?): String {
        val text = value?.toString()?.replace("\"", "\"\"").orEmpty()
        return "\"$text\""
    }

    @Test
    fun run420UniqueRouteCombinationsInsideAppOnEmulator() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = SignalRepository(context)
        val sydney = ZoneId.of("Australia/Sydney")
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        val today = LocalDate.now(sydney)
        val tomorrow = today.plusDays(1)
        val plus3 = today.plusDays(3)

        val stopQueries = listOf(
            "Central Station", "Town Hall Station", "Wynyard Station", "Circular Quay Station",
            "Museum Station", "St James Station", "Redfern Station", "Strathfield Station",
            "Burwood Station", "Ashfield Station", "Newtown Station", "Lidcombe Station",
            "Auburn Station", "Granville Station", "Parramatta Station", "Westmead Station",
            "Blacktown Station", "Penrith Station", "Emu Plains Station", "Hornsby Station",
            "Berowra Station", "Gordon Station", "Chatswood Station", "Epping Station",
            "Eastwood Station", "Rhodes Station", "Homebush Station", "Flemington Station",
            "Sefton Station", "Regents Park Station", "Berala Station", "Chester Hill Station",
            "Bankstown Station", "Campsie Station", "Sydenham Station", "Liverpool Station",
            "Cabramatta Station", "Fairfield Station", "Glenfield Station", "Campbelltown Station",
            "Macarthur Station", "Leppington Station", "Hurstville Station", "Sutherland Station",
            "Cronulla Station", "Waterfall Station", "Wolli Creek Station", "Domestic Airport Station",
            "International Airport Station", "Revesby Station", "Bondi Junction Station", "Edgecliff Station",
            "Kings Cross Station", "Martin Place Station", "Tallawong Station", "Rouse Hill Station",
            "Castle Hill Station", "Macquarie University Station", "Victoria Cross Station", "Gadigal Station",
            "Waterloo Station", "North Sydney Station", "Milsons Point Station", "Artarmon Station",
            "Merrylands Station", "Warwick Farm Station", "Yennora Station", "Canley Vale Station",
            "Dulwich Hill Light Rail", "Randwick Light Rail", "Juniors Kingsford Light Rail",
            "Carlingford Light Rail", "Pyrmont Bay Light Rail", "Central Grand Concourse Light Rail",
            "Manly Wharf", "Parramatta Wharf", "Watsons Bay Wharf", "Mosman Wharf",
            "Taronga Zoo Wharf", "Barangaroo Wharf", "Rydalmere Wharf", "Neutral Bay Wharf",
            "Coogee", "Bondi Beach", "Dee Why", "Mona Vale", "Palm Beach",
            "Hurstville", "Leightonfield Station", "Villawood Station", "Carramar Station",
        )

        // 1. Resolve all stops using the app's real SignalRepository.stops()
        // Keep concurrency modest (2) with 1 retry so we do not self-inflict TfNSW 429 rate limits.
        val outDir = context.getExternalFilesDir(null) ?: context.filesDir
        val resolveFailures = CopyOnWriteArrayList<String>()
        val resolveWarnings = CopyOnWriteArrayList<String>()
        val resolveSem = Semaphore(2)
        val resolvedList = stopQueries.map { q ->
            async(Dispatchers.IO) {
                resolveSem.withPermit {
                    var lastErr: Throwable? = null
                    var stops: List<Stop> = emptyList()
                    for (attempt in 1..3) {
                        try {
                            stops = repo.stops(q)
                            lastErr = null
                            if (stops.isNotEmpty()) break
                        } catch (e: Exception) {
                            lastErr = e
                            Log.w("E2E400", "stops('$q') attempt $attempt failed: ${e.message}")
                        }
                        if (attempt < 3) delay(700L * attempt)
                    }
                    delay(80L)
                    val stop = stops.firstOrNull { it.id.isNotBlank() }
                    if (stop == null) {
                        val reason = lastErr?.message ?: "empty result"
                        resolveFailures += "$q -> $reason"
                        null
                    } else {
                        val baseToken = q.substringBefore(" Light Rail").substringBefore(" Station").substringBefore(" Wharf")
                        if (!stop.name.contains(baseToken, ignoreCase = true) ||
                            (q.contains("Dulwich Hill Light Rail") && !stop.name.contains("Dulwich Hill Light Rail", ignoreCase = true))
                        ) {
                            resolveWarnings += "$q => ${stop.id}:${stop.name}"
                        }
                        q to stop
                    }
                }
            }
        }.awaitAll().filterNotNull()

        Log.i("E2E400", "Resolved ${resolvedList.size}/${stopQueries.size} stops; failures=${resolveFailures.size}; warnings=${resolveWarnings.size}")
        if (resolveFailures.isNotEmpty()) {
            Log.w("E2E400", "Resolve failures: ${resolveFailures.take(15).joinToString(" | ")}")
        }
        val resolvedMap = linkedMapOf<String, Stop>()
        resolvedList.forEach { (q, s) -> resolvedMap[q] = s }
        val names = resolvedMap.keys.toList()
        if (resolvedMap.size < 80) {
            File(outDir, "emulator_400_summary.txt").writeText(buildString {
                appendLine("EMULATOR_DEVICE=PeerMindful_API36")
                appendLine("API_BASE=${BuildConfig.SIGNAL_API_BASE}")
                appendLine("RESOLVED_STOPS=${resolvedMap.size}/${stopQueries.size}")
                appendLine("RESOLVE_FAILURES:")
                resolveFailures.forEach { appendLine("  $it") }
                appendLine("RESOLVE_WARNINGS:")
                resolveWarnings.forEach { appendLine("  $it") }
            })
        }
        assertTrue("Expected >=80 resolved stops, got ${resolvedMap.size}; first failures: ${resolveFailures.take(5)}", resolvedMap.size >= 80)

        // 2. Build 420 unique (origin, destination) pairs covering every stop and key benchmark routes
        data class TimeSlot(val label: String, val date: String, val time: String?)
        val slots = listOf(
            TimeSlot("Now", today.format(fmt), null),
            TimeSlot("Today_0800", today.format(fmt), "08:00"),
            TimeSlot("Today_1330", today.format(fmt), "13:30"),
            TimeSlot("Today_1800", today.format(fmt), "18:00"),
            TimeSlot("Tomorrow_0900", tomorrow.format(fmt), "09:00"),
            TimeSlot("Plus3d_1000", plus3.format(fmt), "10:00"),
        )

        data class RouteCase(val originName: String, val destName: String, val origin: Stop, val dest: Stop, val slot: TimeSlot)
        val seen = linkedSetOf<String>()
        val cases = mutableListOf<RouteCase>()

        fun addCase(o: String, d: String, slot: TimeSlot) {
            if (o == d) return
            val oStop = resolvedMap[o] ?: return
            val dStop = resolvedMap[d] ?: return
            if (oStop.id == dStop.id) return
            if (seen.add("$o|$d")) {
                cases += RouteCase(o, d, oStop, dStop, slot)
            }
        }

        // Priority benchmark routes to cross-verify against official TfNSW / Google info
        val priority = listOf(
            "Town Hall Station" to "Central Station",
            "Sefton Station" to "Liverpool Station",
            "Sefton Station" to "Central Station",
            "Central Station" to "Domestic Airport Station",
            "Central Station" to "International Airport Station",
            "Ashfield Station" to "Manly Wharf",
            "Sefton Station" to "Palm Beach",
            "Parramatta Station" to "Carlingford Light Rail",
            "Circular Quay Station" to "Manly Wharf",
            "Circular Quay Station" to "Parramatta Wharf",
            "Central Station" to "Tallawong Station",
            "Central Station" to "Emu Plains Station",
            "Central Station" to "Berowra Station",
            "Central Station" to "Cronulla Station",
            "Central Station" to "Waterfall Station",
            "Central Station" to "Macarthur Station",
            "Central Station" to "Bondi Junction Station",
            "Central Station" to "Leppington Station",
            "Central Station" to "Randwick Light Rail",
            "Central Station" to "Juniors Kingsford Light Rail",
            "Central Station" to "Dulwich Hill Light Rail",
            "Central Station" to "Coogee",
            "Central Station" to "Bondi Beach",
            "Liverpool Station" to "Circular Quay Station",
        )
        priority.forEachIndexed { idx, (o, d) -> addCase(o, d, slots[idx % slots.size]) }

        // Guarantee every single resolved station appears as an origin
        val rng = Random(20270102L)
        names.forEachIndexed { idx, o ->
            val d = names[(idx + 7 + rng.nextInt(names.size - 1)) % names.size]
            addCase(o, d, slots[cases.size % slots.size])
        }

        // Fill up to 420 unique (origin, destination) combinations
        var guard = 0
        while (cases.size < 420 && guard < 10_000) {
            guard++
            val o = names[rng.nextInt(names.size)]
            val d = names[rng.nextInt(names.size)]
            addCase(o, d, slots[cases.size % slots.size])
        }

        // 3. Execute all 420 cases using the real Android app SignalRepository inside emulator-5554
        val sem = Semaphore(3)
        val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
        val rows = cases.mapIndexed { idx, c ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    val startMs = System.currentTimeMillis()
                    try {
                        var results: List<Journey> = emptyList()
                        var lastErr: Exception? = null
                        for (attempt in 1..2) {
                            try {
                                results = repo.journeys(
                                    from = c.origin.id,
                                    to = c.dest.id,
                                    date = c.slot.date,
                                    time = c.slot.time,
                                    arriveBy = false,
                                )
                                lastErr = null
                                break
                            } catch (e: Exception) {
                                lastErr = e
                                val isRetryable = (e is SignalException.Http && (e.statusCode == 429 || e.statusCode >= 500)) ||
                                    e is SignalException.Connection
                                if (!isRetryable || attempt == 2) throw e
                                delay(900L)
                            }
                        }
                        if (lastErr != null) throw lastErr
                        val elapsedMs = System.currentTimeMillis() - startMs
                        val completed = doneCount.incrementAndGet()
                        if (completed % 50 == 0 || completed == cases.size) {
                            Log.i("E2E400", "Progress: $completed/${cases.size}")
                        }
                        if (results.isEmpty()) {
                            return@withPermit arrayOf<Any>(
                                idx + 1, c.originName, c.origin.id, c.destName, c.dest.id, c.slot.label,
                                "EMPTY", 0, 0, "", "", "", "", elapsedMs, "0 journeys returned"
                            )
                        }
                        val best = results.first()
                        val stopsCount = best.calls.size
                        val modes = best.legs.filter { !it.mode.equals("walk", ignoreCase = true) }
                            .joinToString("+") { it.mode }
                        val lines = best.legs.filter { !it.mode.equals("walk", ignoreCase = true) }
                            .joinToString(" > ") { it.line }
                        val stopNamesPreview = best.calls.joinToString(" -> ") {
                            it.stop.name.substringBefore(',').replace(" Station", "")
                        }
                        val hasRawToken = best.calls.any { rawTokenRegex.containsMatchIn(it.stop.name) } ||
                            rawTokenRegex.containsMatchIn(best.line) ||
                            rawTokenRegex.containsMatchIn(best.destination)
                        val badDest = c.dest.name.contains("Harrington", true) ||
                            c.dest.name.contains("Moonee Beach", true) ||
                            c.dest.name.contains("Umina", true)
                        val badDur = (best.durationMinutes ?: 0) > 240
                        val status = when {
                            hasRawToken -> "RAW_TOKEN"
                            badDest -> "WRONG_DEST"
                            badDur -> "BAD_DUR"
                            best.fare == null -> "NO_FARE"
                            else -> "OK"
                        }
                        arrayOf<Any>(
                            idx + 1, c.originName, c.origin.id, c.destName, c.dest.id, c.slot.label,
                            status, results.size, stopsCount, best.durationMinutes ?: "",
                            best.fare?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "",
                            modes, lines, elapsedMs, stopNamesPreview.take(600)
                        )
                    } catch (e: Exception) {
                        val elapsedMs = System.currentTimeMillis() - startMs
                        arrayOf<Any>(
                            idx + 1, c.originName, c.origin.id, c.destName, c.dest.id, c.slot.label,
                            "ERR", 0, 0, "", "", "", "", elapsedMs, e.message ?: e.javaClass.simpleName
                        )
                    }
                }
            }
        }.awaitAll()

        // 4. Write CSV report inside emulator storage for adb pull
        val outFile = File(outDir, "emulator_400_route_report.csv")
        outFile.bufferedWriter().use { w ->
            w.write("Index,Origin,OriginId,Destination,DestId,TimeWindow,Status,Options,Stops,DurationMin,FareAUD,Modes,Lines,LatencyMs,StopsOrNote\n")
            rows.forEach { r ->
                w.write(r.joinToString(",") { csv(it) })
                w.write("\n")
            }
        }

        // 5. Verify core app invariants across the 6 major hubs (departures + timetable + airport fee + all-modes vehicles)
        val hubIds = listOf("200060", "200020", "216210", "215020", "200070", "10101289")
        val hubCounts = hubIds.map { id -> id to runCatching { repo.departures(id).size }.getOrDefault(0) }
        val centralTimetable = repo.timetable("200060", today.format(fmt), "14:00")
        val allVehicles = repo.vehicles(tripId = null, mode = null, limit = 120)
        val vehicleModes = allVehicles.vehicles.map { it.mode }.toSet()

        val okCount = rows.count { it[6] == "OK" }
        val failRows = rows.filter { it[6] != "OK" }
        val summaryFile = File(outDir, "emulator_400_summary.txt")
        summaryFile.writeText(buildString {
            appendLine("EMULATOR_DEVICE=PeerMindful_API36")
            appendLine("API_BASE=${BuildConfig.SIGNAL_API_BASE}")
            appendLine("RESOLVED_STOPS=${resolvedMap.size}/${stopQueries.size}")
            appendLine("TOTAL_CASES=${rows.size}")
            appendLine("OK_COUNT=$okCount")
            appendLine("NON_OK_COUNT=${failRows.size}")
            appendLine("HUB_DEPARTURES=${hubCounts.joinToString { "${it.first}:${it.second}" }}")
            appendLine("CENTRAL_1400_TIMETABLE_ROWS=${centralTimetable.journeys.size}")
            appendLine("CENTRAL_1400_COMPLETENESS=${centralTimetable.completeness}")
            appendLine("CENTRAL_1400_NEXT_TIME=${centralTimetable.nextTime}")
            appendLine("ALL_VEHICLES_COUNT=${allVehicles.vehicles.size}")
            appendLine("ALL_VEHICLES_MODES=${vehicleModes.joinToString(",")}")
            appendLine("RESOLVE_WARNINGS=${resolveWarnings.size}")
            if (resolveWarnings.isNotEmpty()) {
                resolveWarnings.forEach { appendLine("  WARN: $it") }
            }
            if (resolveFailures.isNotEmpty()) {
                appendLine("RESOLVE_FAILURES=${resolveFailures.size}")
                resolveFailures.forEach { appendLine("  FAIL: $it") }
            }
            appendLine("UNAVAILABLE_FEEDS=${allVehicles.unavailableFeeds.joinToString(",")}")
            if (failRows.isNotEmpty()) {
                appendLine("FAILURES:")
                failRows.take(30).forEach { f ->
                    appendLine("  ${f[0]} ${f[1]} -> ${f[3]} [${f[5]}]: ${f[6]} (${f[14]})")
                }
            }
        })
        Log.i("E2E400", "DONE total=${rows.size} ok=$okCount nonOk=${failRows.size} csv=${outFile.absolutePath}")

        // Fail test loudly only if resolved stops < 80 or severe error rate (>5%)
        assertTrue("Expected >=80 resolved stops, got ${resolvedMap.size}", resolvedMap.size >= 80)
        assertTrue("Expected >=400 unique route cases, got ${rows.size}", rows.size >= 400)
        assertTrue("Expected >=95% OK (got $okCount/${rows.size})", okCount >= (rows.size * 0.95).toInt())
        assertTrue("Expected >=50 Central 14:00 timetable rows", centralTimetable.journeys.size >= 50)
        assertTrue("Expected >=4 vehicle modes in All filter, got $vehicleModes", vehicleModes.size >= 4)
    }
}
