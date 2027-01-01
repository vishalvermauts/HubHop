package com.nextsignal.transit

import android.graphics.Bitmap
import android.util.Log
import android.widget.TimePicker
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Matcher
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Random

/**
 * Full visible, non-headless, real-UI 400-route test running directly inside MainActivity
 * on the Android emulator. Every route is typed into From/To, picked from live dropdown
 * suggestions, searched via "Find a trip", verified on "Compare journeys", opened via
 * "Track live", verified on "Service details", and captured as a real full-screen PNG.
 */
@RunWith(AndroidJUnit4::class)
class RealUi400RoutesE2ETest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val rawTokenRegex = Regex(
        """(?:^|\s|,)(?:unit\s+\d+[^\s,]*|tripid\b[^\s,]*|\.es\d+[^\s,]*|\b(?:loc|sdgs|dist)\b|nsw:\d+[^\s,]*|sj2-[^\s,]*)""",
        RegexOption.IGNORE_CASE,
    )
    private val timePairRegex = Regex("""(\d{1,2}:\d{2})\s*→\s*(\d{1,2}:\d{2})""")
    private val durationRegex = Regex("""\b(\d+)\s*min\b""", RegexOption.IGNORE_CASE)
    private val fareRegex = Regex("""\$\d+\.\d{2}(?:\s+(?:peak|off-peak))?""", RegexOption.IGNORE_CASE)
    private val stopsHeaderRegex = Regex("""Stops\s*\((\d+)\)""")
    private val platformRegex = Regex("""\b(?:Platform|Stand|Wharf|Bay)\s+[A-Z0-9-]+""", RegexOption.IGNORE_CASE)
    private val badRegionalRegex = Regex("""\b(?:Harrington|Moonee Beach|Umina)\b""", RegexOption.IGNORE_CASE)

    private fun csv(value: Any?): String {
        val text = value?.toString()?.replace("\"", "\"\"").orEmpty()
        return "\"$text\""
    }

    private fun waitForNode(
        timeoutMs: Long,
        predicate: () -> Boolean,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { predicate() }.getOrDefault(false)) return true
            Thread.sleep(150L)
        }
        return runCatching { predicate() }.getOrDefault(false)
    }

    private fun collectVisibleTexts(): List<String> {
        return runCatching {
            composeRule.onAllNodes(hasText("", substring = true), useUnmergedTree = false)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .flatMap { node ->
                    buildList {
                        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
                        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
                    }
                }
                .map { it.replace('\n', ' ').trim() }
                .filter { it.isNotBlank() }
                .distinct()
        }.getOrDefault(emptyList())
    }

    private fun captureScreen(file: File): Boolean {
        return try {
            val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return false
            // Save crisp 720p-width PNG (~50-90 KB each) to keep 400 screenshots fast & portable.
            val targetWidth = 720
            val scaled = if (bitmap.width > targetWidth) {
                val targetHeight = (bitmap.height.toFloat() * targetWidth / bitmap.width).toInt()
                Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
            } else {
                bitmap
            }
            FileOutputStream(file).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 90, out)
            }
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
            true
        } catch (e: Exception) {
            Log.w("REALUI400", "Screenshot failed for ${file.name}: ${e.message}")
            false
        }
    }

    private fun setTimePicker(hour: Int, minute: Int): Boolean {
        return try {
            composeRule.onNodeWithText("Now").performScrollTo().performClick()
            Thread.sleep(500L)
            onView(isAssignableFrom(TimePicker::class.java))
                .inRoot(isDialog())
                .perform(object : ViewAction {
                    override fun getConstraints(): Matcher<android.view.View> =
                        isAssignableFrom(TimePicker::class.java)
                    override fun getDescription(): String = "Set TimePicker to $hour:$minute"
                    override fun perform(uiController: UiController, view: android.view.View) {
                        val tp = view as TimePicker
                        tp.hour = hour
                        tp.minute = minute
                    }
                })
            onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
            Thread.sleep(400L)
            true
        } catch (e: Exception) {
            Log.w("REALUI400", "Could not set 09:00 via TimePicker, continuing on Now: ${e.message}")
            runCatching { InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK) }
            false
        }
    }

    private fun ensureOnPlanScreen(): Boolean {
        for (attempt in 1..6) {
            if (runCatching { composeRule.onAllNodesWithTag("plan_input_From").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)) {
                return true
            }
            val editClicked = runCatching {
                val edits = composeRule.onAllNodesWithText("Edit")
                if (edits.fetchSemanticsNodes().isNotEmpty()) {
                    edits[0].performClick()
                    true
                } else false
            }.getOrDefault(false)
            if (editClicked) {
                Thread.sleep(300L)
                continue
            }
            val backClicked = runCatching {
                val backs = composeRule.onAllNodesWithContentDescription("Back")
                if (backs.fetchSemanticsNodes().isNotEmpty()) {
                    backs[0].performClick()
                    true
                } else false
            }.getOrDefault(false)
            if (backClicked) {
                Thread.sleep(300L)
                continue
            }
            val planTabClicked = runCatching {
                val tabs = composeRule.onAllNodesWithText("Plan")
                if (tabs.fetchSemanticsNodes().isNotEmpty()) {
                    tabs[0].performClick()
                    true
                } else false
            }.getOrDefault(false)
            if (planTabClicked) {
                Thread.sleep(400L)
                continue
            }
            Thread.sleep(300L)
        }
        return runCatching { composeRule.onAllNodesWithTag("plan_input_From").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)
    }

    private fun selectStationOnPlan(fieldLabel: String, query: String): String? {
        val inputTag = "plan_input_$fieldLabel"
        val suggestionTag = "plan_suggestion_${fieldLabel}_0"
        val inputNode: SemanticsNodeInteraction = composeRule.onNodeWithTag(inputTag)
        inputNode.performScrollTo()
        inputNode.performClick()
        inputNode.performTextClearance()
        inputNode.performTextInput(query)

        val gotSuggestion = waitForNode(9_000L) {
            composeRule.onAllNodesWithTag(suggestionTag).fetchSemanticsNodes().isNotEmpty()
        }
        if (!gotSuggestion) {
            // Retry once with a tiny nudge (re-trigger search if transient 429)
            inputNode.performTextClearance()
            Thread.sleep(350L)
            inputNode.performTextInput(query)
            val retryOk = waitForNode(8_000L) {
                composeRule.onAllNodesWithTag(suggestionTag).fetchSemanticsNodes().isNotEmpty()
            }
            if (!retryOk) return null
        }

        val pickedNode = composeRule.onNodeWithTag(suggestionTag)
        val pickedLabel = runCatching {
            val info = pickedNode.fetchSemanticsNode()
            info.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }.orEmpty()
                .ifBlank { query }
        }.getOrDefault(query)
        runCatching { pickedNode.performScrollTo() }
        pickedNode.performClick()
        // Pause visibly after picking a station so the user can see the selection settle.
        Thread.sleep(600L)
        return pickedLabel
    }

    @Test
    fun run400RoutesThroughRealVisibleAppUi() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val outDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "real_ui_400")
        val shotsDir = File(outDir, "screenshots")
        shotsDir.mkdirs()
        val csvFile = File(outDir, "real_ui_400_report.csv")
        val summaryFile = File(outDir, "real_ui_400_summary.txt")

        val sydney = ZoneId.of("Australia/Sydney")
        val startTimeStr = LocalDateTime.now(sydney).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))

        // Optional start/end range via instrumentation args (-e start 1 -e end 400) for safe resume.
        val args = InstrumentationRegistry.getArguments()
        val startIdx = args.getString("start")?.toIntOrNull() ?: 1
        val endIdx = args.getString("end")?.toIntOrNull() ?: 400
        val useTimeLabel = args.getString("timeMode") ?: "09:00"

        // 1. Skip onboarding if visible, then open Plan tab
        composeRule.waitForIdle()
        val onOnboarding = waitForNode(4_000L) {
            composeRule.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty()
        }
        if (onOnboarding) {
            composeRule.onNodeWithText("Skip").performClick()
            Thread.sleep(800L)
        }
        waitForNode(6_000L) {
            composeRule.onAllNodesWithText("Plan").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Plan").performClick()
        val onPlan = waitForNode(6_000L) {
            composeRule.onAllNodesWithTag("plan_input_From").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue("Expected Plan screen with From field", onPlan)

        // Set Today 09:00 so daytime trains, Metro, Light Rail, Ferries, and buses are all running.
        val appliedTime = if (useTimeLabel == "Now") {
            "Now"
        } else {
            val parts = useTimeLabel.split(":")
            val h = parts.getOrNull(0)?.toIntOrNull() ?: 9
            val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
            if (setTimePicker(h, m)) String.format(Locale.ROOT, "Today_%02d%02d", h, m) else "Now"
        }
        Log.i("REALUI400", "START range=$startIdx..$endIdx time=$appliedTime startedAt=$startTimeStr")

        // 2. Build 400 unique (origin, destination) Sydney pairs across all 5 modes & lines T1-T9, M1, L1-L4, F1-F9, B1
        val stations = listOf(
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
            "Olympic Park Station", "Dulwich Hill Light Rail", "Randwick Light Rail",
            "Juniors Kingsford Light Rail", "Carlingford Light Rail", "Pyrmont Bay Light Rail",
            "Manly Wharf", "Parramatta Wharf", "Watsons Bay Wharf", "Mosman Wharf",
            "Taronga Zoo Wharf", "Barangaroo Wharf", "Rydalmere Wharf", "Neutral Bay Wharf",
            "Coogee", "Bondi Beach", "Dee Why", "Palm Beach",
        )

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
            "St James Station" to "Barangaroo Wharf",
            "Lidcombe Station" to "Olympic Park Station",
            "Lidcombe Station" to "Bankstown Station",
            "Blacktown Station" to "Liverpool Station",
            "Circular Quay Station" to "Taronga Zoo Wharf",
            "Circular Quay Station" to "Watsons Bay Wharf",
        )

        val seen = linkedSetOf<String>()
        val rawPairs = mutableListOf<Pair<String, String>>()
        fun addPair(o: String, d: String) {
            if (o != d && seen.add("$o|$d")) rawPairs += o to d
        }
        priority.forEach { (o, d) -> addPair(o, d) }

        val rng = Random(20270102L)
        stations.forEachIndexed { idx, o ->
            val d = stations[(idx + 7 + rng.nextInt(stations.size - 1)) % stations.size]
            addPair(o, d)
        }
        var guard = 0
        while (rawPairs.size < 400 && guard < 20_000) {
            guard++
            addPair(stations[rng.nextInt(stations.size)], stations[rng.nextInt(stations.size)])
        }

        // Keep priority 1..30 first; group 31..400 by origin so the test avoids redundant From re-typing
        // while STILL typing every To, picking real dropdown rows, clicking Find a trip, Track live, and screenshotting all 400.
        val head = rawPairs.take(30)
        val tailGrouped = rawPairs.drop(30).sortedBy { it.first }
        val allPairs = head + tailGrouped

        if (startIdx == 1 || !csvFile.exists()) {
            csvFile.writeText(
                "Index,OriginQuery,DestQuery,PickedOrigin,PickedDest,TimeWindow,Status,ScreenCaptured,DepArr,DurationMin,Fare,Platform,CompareFlags,StopsHeader,LiveStatus,UnavailableBanner,RawToken,StopsAndUiPreview,ElapsedMs,Issue\n"
            )
        }

        var lastPickedOriginQuery: String? = null
        var lastPickedOriginLabel: String? = null
        var okCount = 0
        var issueCount = 0

        for (i in (startIdx - 1) until minOf(endIdx, allPairs.size)) {
            val idx = i + 1
            val (originQ, destQ) = allPairs[i]
            val shotName = String.format(Locale.ROOT, "route_%03d.png", idx)
            val shotFile = File(shotsDir, shotName)
            val t0 = System.currentTimeMillis()

            var status = "OK"
            var pickedOrigin = ""
            var pickedDest = ""
            var depArr = ""
            var duration = ""
            var fare = ""
            var platform = ""
            var flags = ""
            var stopsHeader = ""
            var liveStatus = ""
            var unavailBanner = false
            var rawToken = false
            var preview = ""
            var issue = ""
            var shotSaved = false

            try {
                check(ensureOnPlanScreen()) { "Could not return to Plan screen" }

                if (originQ != lastPickedOriginQuery || lastPickedOriginLabel == null) {
                    val picked = selectStationOnPlan("From", originQ)
                    if (picked == null) {
                        status = "ORIGIN_NO_MATCH"
                        issue = "No dropdown suggestion for From='$originQ'"
                        shotSaved = captureScreen(shotFile)
                        throw IllegalStateException(issue)
                    }
                    lastPickedOriginQuery = originQ
                    lastPickedOriginLabel = picked
                }
                pickedOrigin = lastPickedOriginLabel.orEmpty()

                val pickedD = selectStationOnPlan("To", destQ)
                if (pickedD == null) {
                    status = "DEST_NO_MATCH"
                    issue = "No dropdown suggestion for To='$destQ'"
                    shotSaved = captureScreen(shotFile)
                    throw IllegalStateException(issue)
                }
                pickedDest = pickedD

                runCatching { closeSoftKeyboard() }
                Thread.sleep(450L)

                composeRule.onNodeWithText("Find a trip").performScrollTo().performClick()

                val settled = waitForNode(18_000L) {
                    val hasFinding = composeRule.onAllNodesWithText("Finding available journeys…").fetchSemanticsNodes().isNotEmpty()
                    val hasTrack = composeRule.onAllNodesWithText("Track live").fetchSemanticsNodes().isNotEmpty()
                    val hasDetails = composeRule.onAllNodesWithText("Details").fetchSemanticsNodes().isNotEmpty()
                    val hasEmpty = composeRule.onAllNodesWithText("No journeys found").fetchSemanticsNodes().isNotEmpty()
                    val hasErr = composeRule.onAllNodesWithText("Couldn't load journeys").fetchSemanticsNodes().isNotEmpty()
                    !hasFinding && (hasTrack || hasDetails || hasEmpty || hasErr)
                }
                // Let Compare journeys fully settle (all live badges, fares, platforms, options) before acting.
                Thread.sleep(1_200L)

                val compareTexts = collectVisibleTexts()
                val compareJoined = compareTexts.joinToString(" | ")
                depArr = timePairRegex.find(compareJoined)?.value.orEmpty()
                duration = durationRegex.find(compareJoined)?.groupValues?.getOrNull(1).orEmpty()
                fare = fareRegex.find(compareJoined)?.value.orEmpty()
                platform = platformRegex.find(compareJoined)?.value.orEmpty()
                flags = listOf("Fastest", "Direct", "Via Metro", "Live", "On time", "late", "Cancelled")
                    .filter { kw -> compareJoined.contains(kw, ignoreCase = true) }
                    .joinToString("/")

                if (rawTokenRegex.containsMatchIn(compareJoined)) rawToken = true
                val badDest = badRegionalRegex.containsMatchIn(pickedDest)

                val hasEmpty = compareTexts.any { it.contains("No journeys found", true) }
                val hasErr = compareTexts.any { it.contains("Couldn't load journeys", true) }
                val hasTrack = runCatching { composeRule.onAllNodesWithText("Track live").fetchSemanticsNodes().isNotEmpty() }.getOrDefault(false)

                if (!settled || hasErr || hasEmpty) {
                    status = when {
                        hasErr -> "LOAD_ERR"
                        hasEmpty -> "EMPTY"
                        else -> "TIMEOUT"
                    }
                    issue = compareTexts.take(8).joinToString(" / ").take(180)
                    shotSaved = captureScreen(shotFile)
                } else if (hasTrack) {
                    composeRule.onAllNodesWithText("Track live")[0].performClick()
                    waitForNode(14_000L) {
                        val hasStops = composeRule.onAllNodesWithText("Stops (", substring = true).fetchSemanticsNodes().isNotEmpty()
                        val hasStopTracking = composeRule.onAllNodesWithText("Stop tracking").fetchSemanticsNodes().isNotEmpty()
                        hasStops && hasStopTracking
                    }
                    // Wait for live train status, station list, curved rail line, and MapLibre map tiles to fully load.
                    waitForNode(5_000L) {
                        val texts = collectVisibleTexts()
                        texts.any {
                            it.startsWith("Live", true) ||
                                it.startsWith("Last seen", true) ||
                                it.startsWith("Scheduled", true)
                        }
                    }
                    Thread.sleep(3_200L)
                    shotSaved = captureScreen(shotFile)
                    Thread.sleep(400L)

                    val serviceTexts = collectVisibleTexts()
                    val serviceJoined = serviceTexts.joinToString(" | ")
                    stopsHeader = stopsHeaderRegex.find(serviceJoined)?.value.orEmpty()
                    liveStatus = serviceTexts.firstOrNull {
                        it.startsWith("Live", true) || it.startsWith("Last seen", true) || it.startsWith("Scheduled", true)
                    }.orEmpty()
                    unavailBanner = serviceJoined.contains("Full stop list is unavailable", ignoreCase = true)
                    if (rawTokenRegex.containsMatchIn(serviceJoined)) rawToken = true

                    val stopLinePreview = serviceTexts
                        .filter {
                            !it.equals("Home", true) && !it.equals("Plan", true) &&
                                !it.equals("Live map", true) && !it.equals("Saved", true) &&
                                !it.equals("Street", true) && !it.equals("Route", true) &&
                                !it.equals("Recentre", true) && !it.equals("Back", true) &&
                                !it.equals("Settings", true) && !it.equals("Service alerts", true) &&
                                !it.equals("Timetable", true) && !it.equals("Stop tracking", true) &&
                                !it.equals("Service details", true)
                        }
                        .take(18)
                        .joinToString(" | ")
                    preview = stopLinePreview.take(360)

                    // Navigate back visibly to Compare journeys -> Plan
                    runCatching { composeRule.onNodeWithContentDescription("Back").performClick() }
                    Thread.sleep(700L)

                    val issues = mutableListOf<String>()
                    if (unavailBanner) issues += "False 'Full stop list is unavailable' banner"
                    if (rawToken) issues += "Raw TfNSW token visible in UI"
                    if (badDest) issues += "Regional fuzzy destination '$pickedDest'"
                    if (stopsHeader.isBlank()) issues += "Missing Stops (N) header"
                    if (fare.isBlank()) issues += "Missing fare on Compare journeys"
                    if (serviceTexts.any { it.contains("Platform 2", true) && destQ.contains("Airport", true) && !it.contains("Airport", true) }) {
                        issues += "Airport stop shown only as Platform 2"
                    }
                    if (issues.isNotEmpty()) {
                        status = "UI_ISSUE"
                        issue = issues.joinToString("; ")
                    }
                } else {
                    shotSaved = captureScreen(shotFile)
                    preview = compareJoined.take(320)
                    status = if (rawToken) "UI_ISSUE" else "NO_TRACK_BTN"
                    issue = if (rawToken) "Raw token in Compare screen" else "No Track live button shown"
                }

                // Return to Plan screen visibly for next route
                ensureOnPlanScreen()
                Thread.sleep(500L)
            } catch (e: Exception) {
                if (status == "OK") {
                    status = "UI_ERR"
                    issue = (e.message ?: e.javaClass.simpleName).replace('\n', ' ').take(180)
                }
                if (!shotSaved) shotSaved = captureScreen(shotFile)
                lastPickedOriginQuery = null
                lastPickedOriginLabel = null
                runCatching { ensureOnPlanScreen() }
            }

            val elapsedMs = System.currentTimeMillis() - t0
            if (status == "OK") okCount++ else issueCount++

            val row = listOf(
                idx, originQ, destQ, pickedOrigin, pickedDest, appliedTime, status,
                if (shotSaved) shotName else "", depArr, duration, fare, platform, flags,
                stopsHeader, liveStatus, unavailBanner, rawToken, preview, elapsedMs, issue,
            ).joinToString(",") { csv(it) }
            csvFile.appendText("$row\n")

            Log.i("REALUI400", "$idx/400 $originQ -> $destQ | $status | $stopsHeader | $depArr $duration $fare | ${elapsedMs}ms | $issue")
        }

        val endTimeStr = LocalDateTime.now(sydney).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        summaryFile.writeText(buildString {
            appendLine("EMULATOR_DEVICE=PeerMindful_API36")
            appendLine("API_BASE=${BuildConfig.SIGNAL_API_BASE}")
            appendLine("MODE=REAL_VISIBLE_UI_COMPOSE_TEST")
            appendLine("STARTED_AT_SYDNEY=$startTimeStr")
            appendLine("FINISHED_AT_SYDNEY=$endTimeStr")
            appendLine("TIME_WINDOW=$appliedTime")
            appendLine("RANGE=$startIdx..$endIdx")
            appendLine("OK_COUNT=$okCount")
            appendLine("ISSUE_COUNT=$issueCount")
            appendLine("CSV_PATH=${csvFile.absolutePath}")
            appendLine("SHOTS_DIR=${shotsDir.absolutePath}")
        })
        Log.i("REALUI400", "DONE range=$startIdx..$endIdx ok=$okCount issues=$issueCount csv=${csvFile.absolutePath}")
    }
}
