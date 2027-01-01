package com.nextsignal.transit

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.Locale

private val SignalInk @Composable get() = MaterialTheme.colorScheme.onSurface
private val SignalMuted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val SignalPrimary @Composable get() = MaterialTheme.colorScheme.primary
private val SignalLiveGreen = Color(0xFF1E9E5A)
private val SignalAmber = Color(0xFFD97706)
private val SignalRed = Color(0xFFDC2626)

private val popularStations = listOf(
    Stop("216210", "Sefton"),
    Stop("200060", "Central"),
    Stop("215020", "Parramatta"),
    Stop("206710", "Chatswood"),
)

private val LEADING_PLATFORM_PREFIX = Regex("^(?:platform|stand|wharf|stop|bay)\\s+", RegexOption.IGNORE_CASE)
private val EXTRACTED_PLATFORM_TOKEN_REGEX = Regex("\\b(platform|stand|wharf|bay)\\s+([A-Za-z0-9]{1,5})\\b", RegexOption.IGNORE_CASE)
private val STREET_OR_STOP_NAME_REGEX = Regex("(?:,|\\b(?:opp|at|near|before|after|st|rd|ave|pde|pl|dr|ln|hwy|blvd|cr|cres|tce|way|stop|station|wharf)\\b)", RegexOption.IGNORE_CASE)
private val PLACEHOLDER_PLATFORM_TOKEN_REGEX = Regex("^X\\d+$", RegexOption.IGNORE_CASE)
private val SHORT_P_PREFIX = Regex("^P(?=[0-9A-Z])")
private val NIGHT_RIDE_LINE_REGEX = Regex("^N\\d+", RegexOption.IGNORE_CASE)
private val NUMERIC_BUS_LINE_REGEX = Regex("^\\d+[A-Z]?$", RegexOption.IGNORE_CASE)
private val LINE_TOKEN_REGEX = Regex(
    "\\b(T[1-9]|M\\d+|MFF|L[1-4]|F(?:10|[1-9])|BMT|CCN|SCO|SHL|HUN|NLR|STKN|B1|N\\d+[A-Z]?|\\d{1,3}[A-Z]?)\\b",
    RegexOption.IGNORE_CASE,
)
private val REGIONAL_TRAIN_NUMBERS = setOf("31", "32", "33", "34", "223", "224", "621", "622", "623", "624") +
    (631..644).map { it.toString() }

internal fun cleanRiderLabel(raw: String?, fallback: String = ""): String {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return fallback
    val cleaned = sanitizeRiderText(value)
    return cleaned.ifBlank { fallback }
}

internal fun formatDistanceAway(meters: Int?, approximate: Boolean = false): String? {
    if (meters == null || meters < 0) return null
    val prefix = if (approximate) "~" else ""
    return if (meters < 1000) "$prefix$meters m away" else String.format(Locale.ROOT, "%s%.1f km away", prefix, meters / 1000.0)
}

internal fun closestBadgeLabel(mode: VehicleMode?): String = when (mode) {
    VehicleMode.FERRY -> "Closest wharf"
    VehicleMode.BUS -> "Closest stop"
    else -> "Closest station"
}

/** Formats a raw platform identifier into human text ("Platform 1", "Stand G", "Wharf 3") or null when empty/street name. */
internal fun formatPlatform(platform: String?, mode: String?): String? {
    val raw = platform?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) && it != "—" } ?: return null
    if (isRawTfnswToken(raw)) return null
    val m = mode?.trim()?.lowercase().orEmpty()
    val extracted = EXTRACTED_PLATFORM_TOKEN_REGEX.find(raw)
    if (extracted != null) {
        val prefix = extracted.groupValues[1].lowercase()
        val token = extracted.groupValues[2].trim()
        if (token.isNotEmpty() && !isRawTfnswToken(token) && !PLACEHOLDER_PLATFORM_TOKEN_REGEX.matches(token)) {
            val noun = when {
                prefix == "wharf" || m == "ferry" -> "Wharf"
                prefix == "stand" || prefix == "bay" || m == "bus" || m.contains("nightride") -> "Stand"
                else -> "Platform"
            }
            return "$noun $token"
        }
        if (PLACEHOLDER_PLATFORM_TOKEN_REGEX.matches(token)) return null
    }
    val cleaned = raw
        .replace(LEADING_PLATFORM_PREFIX, "")
        .replace(SHORT_P_PREFIX, "")
        .trim()
    if (cleaned.isEmpty() || isRawTfnswToken(cleaned) || PLACEHOLDER_PLATFORM_TOKEN_REGEX.matches(cleaned)) return null
    if (cleaned.length > 12 || STREET_OR_STOP_NAME_REGEX.containsMatchIn(cleaned)) return null
    if (cleaned.contains('.') || cleaned.contains(':')) return null
    val noun = when {
        m == "ferry" || raw.startsWith("wharf", ignoreCase = true) -> "Wharf"
        m == "bus" || m.contains("nightride") || raw.startsWith("stand", ignoreCase = true) || raw.startsWith("bay", ignoreCase = true) -> "Stand"
        else -> "Platform"
    }
    return "$noun $cleaned"
}

private fun modeFallbackCode(mode: String): String = when (mode.trim().lowercase()) {
    "metro" -> "M1"
    "light_rail", "lightrail", "light rail" -> "L1"
    "ferry" -> "F1"
    "bus" -> "Bus"
    else -> "Train"
}

/** Extracts a concise, official TfNSW line code (e.g. "T1", "M1", "L2", "F1", "N50", "412"). */
internal fun extractLineCode(line: String, mode: String): String {
    val trimmed = line.trim()
    val lower = trimmed.lowercase()
    when {
        lower.contains("blue mountains") -> return "BMT"
        lower.contains("central coast") -> return "CCN"
        lower.contains("south coast") -> return "SCO"
        lower.contains("hunter line") -> return "HUN"
        lower.contains("southern highlands") -> return "SHL"
        lower.contains("manly fast ferry") -> return "MFF"
        lower.contains("b-line") -> return "B1"
        lower.contains("newcastle light rail") -> return "NLR"
        lower.contains("stockton") -> return "STKN"
    }
    if (trimmed.isEmpty() || isRawTfnswToken(trimmed)) {
        return modeFallbackCode(mode)
    }
    val match = LINE_TOKEN_REGEX.find(trimmed)
    if (match != null) return match.value.uppercase()
    val firstWord = trimmed.substringBefore(' ').trim()
    if (firstWord.isEmpty() ||
        isRawTfnswToken(firstWord) ||
        firstWord.equals("unit", ignoreCase = true) ||
        firstWord.equals("tripid", ignoreCase = true) ||
        firstWord.equals("loc", ignoreCase = true) ||
        firstWord.equals("sdgs", ignoreCase = true) ||
        firstWord.equals("dist", ignoreCase = true)
    ) {
        return modeFallbackCode(mode)
    }
    if (firstWord.length <= 6 && firstWord.any(Char::isDigit)) return firstWord.uppercase()
    return if (firstWord.length <= 6 && firstWord.all(Char::isLetter)) firstWord.uppercase() else modeFallbackCode(mode)
}

/** Official TfNSW line color pair (background, foreground text). */
internal fun officialLineColors(line: String, mode: String): Pair<Color, Color> {
    val code = extractLineCode(line, mode).uppercase()
    val loweredMode = mode.trim().lowercase()
    return when {
        code == "T1" -> Color(0xFFF99D1C) to Color.Black
        code == "T2" -> Color(0xFF0098CD) to Color.White
        code == "T3" -> Color(0xFFF37021) to Color.White
        code == "T4" -> Color(0xFF005AA3) to Color.White
        code == "T5" -> Color(0xFFC4258F) to Color.White
        code == "T6" -> Color(0xFF7C3E21) to Color.White
        code == "T7" -> Color(0xFF6F818E) to Color.White
        code == "T8" -> Color(0xFF00954C) to Color.White
        code == "T9" -> Color(0xFFD11F2F) to Color.White
        code == "M1" || loweredMode == "metro" -> Color(0xFF168388) to Color.White
        code == "BMT" -> Color(0xFFF99D1C) to Color.Black
        code == "CCN" -> Color(0xFFD11F2F) to Color.White
        code == "HUN" -> Color(0xFF833134) to Color.White
        code == "SCO" -> Color(0xFF005AA3) to Color.White
        code == "SHL" -> Color(0xFF00954C) to Color.White
        code == "TRAINS" -> Color(0xFFF6891F) to Color.Black
        code == "COACHES" -> Color(0xFF732A82) to Color.White
        code == "L1" -> Color(0xFFBE1622) to Color.White
        code == "L2" -> Color(0xFFDD1E25) to Color.White
        code == "L3" -> Color(0xFF781140) to Color.White
        code == "L4" -> Color(0xFFBB2043) to Color.White
        code == "NLR" -> Color(0xFFEE343F) to Color.White
        loweredMode == "lightrail" || loweredMode == "light_rail" || loweredMode == "light rail" -> Color(0xFFE31937) to Color.White
        code == "F1" -> Color(0xFF00774B) to Color.White
        code == "F2" -> Color(0xFF144734) to Color.White
        code == "F3" -> Color(0xFF648C3C) to Color.White
        code == "F4" -> Color(0xFFBFD730) to Color.Black
        code == "F5" -> Color(0xFF286142) to Color.White
        code == "F6" -> Color(0xFF00AB51) to Color.Black
        code == "F7" -> Color(0xFF00B189) to Color.Black
        code == "F8" -> Color(0xFF55622B) to Color.White
        code == "F9" -> Color(0xFF65B32E) to Color.Black
        code == "F10" || code == "STKN" -> Color(0xFF5AB031) to Color.White
        code == "MFF" || code.startsWith("F") || loweredMode == "ferry" -> Color(0xFF00774B) to Color.White
        NIGHT_RIDE_LINE_REGEX.containsMatchIn(code) || loweredMode.contains("nightride") || line.contains("nightride", true) -> Color(0xFF14161B) to Color.White
        code == "B1" -> Color(0xFFF6A800) to Color.Black
        loweredMode == "bus" || NUMERIC_BUS_LINE_REGEX.matches(code) -> Color(0xFF0082B8) to Color.White
        else -> Color(0xFFF37021) to Color.White
    }
}

internal fun inferTransferLegMode(line: String, fallbackMode: String): String {
    val code = extractLineCode(line, fallbackMode).uppercase()
    return when {
        code == "M1" || code == "METRO" -> "metro"
        code.matches(Regex("^L[1-4]$")) || code == "NLR" -> "lightrail"
        code == "MFF" || code == "STKN" || code.matches(Regex("^F\\d{1,2}$")) -> "ferry"
        code == "B1" ||
            NIGHT_RIDE_LINE_REGEX.containsMatchIn(code) ||
            NUMERIC_BUS_LINE_REGEX.matches(code) ||
            code.matches(Regex("^M\\d{2}$")) ||
            code.matches(Regex("^\\d{2}[A-Z]\\d?$")) ||
            code.matches(Regex("^\\d{2}[A-Z]{2}$")) -> "bus"
        code.matches(Regex("^T[1-9]$")) || code in setOf("BMT", "CCN", "HUN", "SCO", "SHL") -> "train"
        else -> fallbackMode
    }
}

/** Human-friendly operator/mode label for cards and detail screens. */
internal fun friendlyModeLabel(line: String, mode: String): String {
    val code = extractLineCode(line, mode).uppercase()
    val loweredMode = mode.trim().lowercase()
    return when {
        NIGHT_RIDE_LINE_REGEX.containsMatchIn(code) || loweredMode.contains("nightride") || line.contains("nightride", true) -> "NightRide Bus"
        code == "MFF" || line.contains("manly fast ferry", ignoreCase = true) -> "Manly Fast Ferry"
        loweredMode == "ferry" || code == "STKN" || code.startsWith("F") -> "Sydney Ferries"
        code == "M1" || code == "METRO" || loweredMode == "metro" -> "Sydney Metro"
        code.startsWith("L") || code == "NLR" || loweredMode == "lightrail" || loweredMode == "light_rail" || loweredMode == "light rail" -> "Light Rail"
        code in setOf("BMT", "CCN", "SCO", "SHL", "HUN") -> "NSW TrainLink"
        code == "B1" -> "B-Line Bus"
        loweredMode == "bus" || NUMERIC_BUS_LINE_REGEX.matches(code) -> "Bus"
        else -> "Sydney Trains"
    }
}

private fun cleanSubtitle(line: String, destination: String, mode: String): String {
    val label = friendlyModeLabel(line, mode)
    val cleanDest = cleanRiderLabel(destination.substringBefore(','))
    val via = if (cleanDest.contains("via", true)) "" else null
    val code = extractLineCode(line, mode)
    return when (code) {
        "L1" -> "Dulwich Hill Line"
        "L2" -> "Randwick Line"
        "L3" -> "Kingsford Line"
        "L4" -> "Westmead & Carlingford"
        "M1" -> "Sydney Metro"
        "F1" -> "Manly Ferry"
        "F3" -> "Parramatta River Ferry"
        "MFF" -> "Manly Fast Ferry"
        else -> if (via == null) label else label
    }
}

@Composable
private fun PulsingLiveDot(
    color: Color = SignalLiveGreen,
    active: Boolean = true,
    sizeDp: Int = 7,
) {
    val animatorsEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    if (!active || !animatorsEnabled) {
        Box(
            Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(color),
        )
        return
    }
    val transition = rememberInfiniteTransition(label = "live-dot")
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1300), RepeatMode.Reverse),
        label = "live-dot-pulse",
    )
    Box(
        Modifier.size((sizeDp + 5).dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size((sizeDp + 4).dp)
                .graphicsLayer {
                    val s = 0.78f + pulse * 0.35f
                    scaleX = s
                    scaleY = s
                    alpha = 0.42f - pulse * 0.30f
                }
                .clip(CircleShape)
                .background(color),
        )
        Box(
            Modifier
                .size(sizeDp.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

internal fun occupancyLevel(occupancy: String?): Pair<Int, String>? {
    val raw = occupancy?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return null
    return when {
        raw.contains("EMPTY") || raw.contains("MANY_SEATS") || raw == "QUIET" -> 1 to "Quiet"
        raw.contains("FEW_SEATS") || raw == "MODERATE" -> 2 to "Moderate"
        raw.contains("CRUSHED") || raw.contains("FULL") || raw.contains("NOT_ACCEPTING") -> 3 to "Full"
        raw.contains("STANDING") || raw == "BUSY" -> 3 to "Busy"
        else -> null
    }
}

@Composable
internal fun OccupancyBars(occupancy: String?, modifier: Modifier = Modifier) {
    val (level, label) = occupancyLevel(occupancy) ?: return
    val activeColor = when (level) {
        1 -> SignalLiveGreen
        2 -> SignalAmber
        else -> SignalRed
    }
    val emptyColor = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        repeat(3) { i ->
            val h = (6 + i * 3).dp
            Box(
                Modifier
                    .width(3.dp)
                    .height(h)
                    .clip(RoundedCornerShape(1.5.dp))
                    .background(if (i < level) activeColor else emptyColor),
            )
        }
        Spacer(Modifier.width(3.dp))
        Text(label, fontSize = 10.sp, color = SignalMuted, maxLines = 1)
    }
}

@Composable
fun SignalHeader(
    title: String,
    onBack: (() -> Unit)? = null,
    onAlerts: (() -> Unit)? = null,
    onSettings: (() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = if (onBack != null) 6.dp else 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.semantics { contentDescription = "Back" },
            ) {
                SignalGlyph("back", Modifier.size(21.dp), SignalInk)
            }
        } else {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(SignalPrimary),
                contentAlignment = Alignment.Center,
            ) {
                SignalGlyph("signal", Modifier.size(17.dp), MaterialTheme.colorScheme.onPrimary)
            }
            Spacer(Modifier.width(10.dp))
        }
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = SignalInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onAlerts != null) {
            IconButton(
                onClick = onAlerts,
                modifier = Modifier.semantics { contentDescription = "Service alerts" },
            ) {
                SignalGlyph("bell", Modifier.size(20.dp), SignalInk)
            }
        }
        if (onSettings != null) {
            IconButton(
                onClick = onSettings,
                modifier = Modifier.semantics { contentDescription = "Settings" },
            ) {
                SignalGlyph("settings", Modifier.size(20.dp), SignalInk)
            }
        }
    }
}

@Composable
fun SignalBottomBar(selected: NextScreen, onSelect: (NextScreen) -> Unit) {
    Column {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.75.dp)
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
            listOf(
                Triple(NextScreen.DEPARTURES, "Home", "home"),
                Triple(NextScreen.PLAN, "Plan", "route"),
                Triple(NextScreen.LIVE, "Live map", "pin"),
                Triple(NextScreen.SAVED, "Saved", "bookmark"),
            ).forEach { (screen, label, glyph) ->
                NavigationBarItem(
                    selected = selected == screen,
                    onClick = { onSelect(screen) },
                    icon = {
                        SignalGlyph(
                            glyph,
                            Modifier.size(22.dp),
                            if (selected == screen) SignalPrimary else SignalMuted,
                        )
                    },
                    label = {
                        Text(
                            label,
                            fontSize = 11.sp,
                            fontWeight = if (selected == screen) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    },
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// 3-step Onboarding (Welcome, Home station, Optional Work/School)
// -----------------------------------------------------------------------------

@Composable
fun OnboardingScreen(
    stationQuery: String,
    stationMatches: List<Stop>,
    selectedStation: Stop?,
    workQuery: String,
    workMatches: List<Stop>,
    selectedWork: Stop?,
    onHomeQueryChange: (String) -> Unit,
    onClearHomeQuery: () -> Unit,
    onSelectHome: (Stop) -> Unit,
    onWorkQueryChange: (String) -> Unit,
    onClearWorkQuery: () -> Unit,
    onSelectWork: (Stop) -> Unit,
    onComplete: (Stop?, Stop?) -> Unit,
    step: Int = 0,
    onStepChange: (Int) -> Unit = {},
    selectedHome: Stop? = null,
) {
    var currentStep by rememberSaveable { mutableIntStateOf(step) }
    LaunchedEffect(step) {
        currentStep = step
    }
    val totalSteps = 3
    fun setStep(next: Int) {
        val clamped = next.coerceIn(0, totalSteps - 1)
        currentStep = clamped
        onStepChange(clamped)
    }
    val home = selectedHome ?: selectedStation
    val work = selectedWork
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            // Top bar: brand + Skip
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(SignalPrimary),
                    contentAlignment = Alignment.Center,
                ) {
                    SignalGlyph("signal", Modifier.size(16.dp), MaterialTheme.colorScheme.onPrimary)
                }
                Spacer(Modifier.width(8.dp))
                Text("Next Signal", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onComplete(home, null) }) {
                    Text("Skip", color = SignalMuted)
                }
            }

            Spacer(Modifier.height(14.dp))

            // Progress dots
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(totalSteps) { index ->
                    Box(
                        Modifier
                            .height(4.dp)
                            .width(if (index == currentStep) 28.dp else 10.dp)
                            .clip(CircleShape)
                            .background(if (index <= currentStep) SignalPrimary else MaterialTheme.colorScheme.outlineVariant),
                    )
                }
            }

            Spacer(Modifier.height(22.dp))

            // Step content
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                when (currentStep) {
                    0 -> {
                        item {
                            Text(
                                "Sydney transit,\nmade simple",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 36.sp,
                                color = SignalInk,
                            )
                        }
                        item {
                            Text(
                                "One-tap commutes, live vehicles, platform numbers, and real Opal fares.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SignalMuted,
                            )
                        }
                        item {
                            Surface(
                                shape = RoundedCornerShape(18.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
                            ) {
                                Column {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text("Home → Work", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, color = SignalInk)
                                            Text("Sefton → Central · $4.33 peak", style = MaterialTheme.typography.bodySmall, color = SignalMuted)
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = SignalPrimary,
                                        ) {
                                            Text(
                                                "28 min",
                                                color = MaterialTheme.colorScheme.onPrimary,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    OnboardingPreviewRow("T3", "train", "Central via City Circle", "Platform 1 · $3.03 off-peak", "4m", "Live", SignalLiveGreen)
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    OnboardingPreviewRow("M1", "metro", "Chatswood", "Platform 2 · Live map", "9m", "Live", SignalLiveGreen)
                                }
                            }
                        }
                    }

                    1 -> {
                        item {
                            Text(
                                "Choose your\nhome station",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 36.sp,
                                color = SignalInk,
                            )
                        }
                        item {
                            Text(
                                "Your Home screen shows the next trains and buses leaving here.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SignalMuted,
                            )
                        }
                        item {
                            OutlinedTextField(
                                value = stationQuery,
                                onValueChange = onHomeQueryChange,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Search Sydney stations") },
                                trailingIcon = if (stationQuery.isNotEmpty()) {
                                    { ClearTextButton(onClearHomeQuery) }
                                } else null,
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                            )
                        }
                        if (stationQuery.isNotBlank() && stationMatches.isNotEmpty()) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                                ) {
                                    Column {
                                        stationMatches.take(5).forEachIndexed { idx, stop ->
                                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            SuggestionRow(stop) {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                onSelectHome(stop)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            OnboardingQuickPicks(
                                selected = home,
                                onSelect = { stop ->
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onSelectHome(stop)
                                },
                            )
                        }
                        home?.let { picked ->
                            item {
                                Text(
                                    "Selected: ${picked.name}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SignalLiveGreen,
                                )
                            }
                        }
                    }

                    else -> {
                        item {
                            Text(
                                "Work or school\nstation (optional)",
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                lineHeight = 36.sp,
                                color = SignalInk,
                            )
                        }
                        item {
                            Text(
                                "We’ll pin one-tap Home → Work and Work → Home routes right on your Home screen.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = SignalMuted,
                            )
                        }
                        item {
                            OutlinedTextField(
                                value = workQuery,
                                onValueChange = onWorkQueryChange,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text("Search work or school station") },
                                trailingIcon = if (workQuery.isNotEmpty()) {
                                    { ClearTextButton(onClearWorkQuery) }
                                } else null,
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                            )
                        }
                        if (workQuery.isNotBlank() && workMatches.isNotEmpty()) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                                ) {
                                    Column {
                                        workMatches.take(5).forEachIndexed { idx, stop ->
                                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                            SuggestionRow(stop) {
                                                focusManager.clearFocus()
                                                keyboardController?.hide()
                                                onSelectWork(stop)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            OnboardingQuickPicks(
                                selected = work,
                                onSelect = { stop ->
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onSelectWork(stop)
                                },
                            )
                        }
                        if (home != null && work != null && home.id != work.id) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                                ) {
                                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text("Shortcuts to be added", style = MaterialTheme.typography.labelSmall, color = SignalMuted, fontWeight = FontWeight.Bold)
                                        Text("Home → Work · ${home.name} → ${work.name}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = SignalInk)
                                        Text("Work → Home · ${work.name} → ${home.name}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = SignalInk)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Footer buttons
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (currentStep > 0) {
                    OutlinedButton(
                        onClick = { setStep(currentStep - 1) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(50.dp),
                    ) {
                        Text("Back")
                    }
                }
                Button(
                    onClick = {
                        if (currentStep < totalSteps - 1) {
                            setStep(currentStep + 1)
                        } else {
                            onComplete(home, work?.takeIf { it.id != home?.id })
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp),
                ) {
                    Text(
                        when {
                            currentStep < totalSteps - 1 -> "Next"
                            work != null -> "Save & go to Home"
                            else -> "Go to Home"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingQuickPicks(selected: Stop?, onSelect: (Stop) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            "Quick picks",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = SignalMuted,
        )
        popularStations.chunked(2).forEach { pair ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                pair.forEach { stop ->
                    val isSelected = selected?.id == stop.id
                    Surface(
                        onClick = { onSelect(stop) },
                        modifier = Modifier
                            .weight(1f)
                            .border(
                                width = if (isSelected) 2.dp else 1.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                shape = RoundedCornerShape(14.dp),
                            ),
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val stopMode = stopGlyphMode(stop)
                            SignalGlyph(
                                name = modeGlyphName(stopMode),
                                modifier = Modifier.size(16.dp),
                                tint = if (isSelected) SignalPrimary else SignalMuted,
                                contentDescription = modeContentDescription(stopMode),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                cleanRiderLabel(stop.name, "Station"),
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingPreviewRow(
    line: String,
    mode: String,
    destination: String,
    platform: String,
    countdown: String,
    status: String,
    statusColor: Color,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModeBadge(line, mode)
        Column(Modifier.weight(1f)) {
            Text(destination, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            Text(platform, color = SignalMuted, style = MaterialTheme.typography.bodySmall)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(countdown, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            Text(status, color = statusColor, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun OnboardingFeatureCard(badge: String, badgeColor: Color, title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(badgeColor)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(badge, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                Text(body, color = SignalMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Home screen (Saved routes, quick actions, and next departures from Home)
// -----------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeparturesScreen(
    station: Stop,
    departures: List<Journey>,
    query: String,
    matches: List<Stop>,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit = { onQueryChange("") },
    onSelectStop: (Stop) -> Unit,
    onOpenTimetable: () -> Unit,
    onOpenJourney: (Journey) -> Unit,
    onTrackJourney: (Journey) -> Unit,
    isLoading: Boolean,
    error: String?,
    nearby: List<Stop> = emptyList(),
    nearbyLoading: Boolean = false,
    onNearby: () -> Unit = {},
    nearbyBusDepartures: List<Journey> = emptyList(),
    savedCommutes: List<SavedCommute> = emptyList(),
    onOpenCommute: (SavedCommute) -> Unit = {},
    onRemoveCommute: (String) -> Unit = {},
    onAddCommute: () -> Unit = {},
    onOpenLiveMap: () -> Unit = {},
    onOpenAlerts: () -> Unit = {},
    alertCount: Int = 0,
    onRetry: () -> Unit = {},
    onOpenSaved: () -> Unit = {},
    departuresFromCache: Boolean = false,
    lastFetchedAt: Long? = null,
    homeStation: Stop? = null,
    onReturnToHome: () -> Unit = {},
    nearbyLocationInfo: NearbyLocationResult? = null,
    onRequestPreciseLocation: () -> Unit = {},
    savedTripAlerts: List<ServiceAlert> = emptyList(),
) {
    var mode by rememberSaveable { mutableStateOf<VehicleMode?>(null) }
    var managingRoutes by remember { mutableStateOf(false) }
    var showAllDepartures by rememberSaveable { mutableStateOf(false) }
    var lastStationId by rememberSaveable { mutableStateOf(station.id) }
    val now = rememberDepartureClock()
    val twelve = LocalTwelveHourClock.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val availableModes = remember(departures) { departures.map { it.mode }.toSet() }
    LaunchedEffect(availableModes) {
        if (mode != null && mode !in availableModes) mode = null
    }
    LaunchedEffect(station.id) {
        if (lastStationId != station.id) {
            lastStationId = station.id
            showAllDepartures = false
        }
    }
    val stationBase = remember(station.name) {
        station.name.substringBefore(',')
            .replace(Regex("\\s+Station$", RegexOption.IGNORE_CASE), "")
            .trim()
    }
    val visible = upcomingDepartures(departures, now)
        .filter { mode == null || it.mode == mode }
        .filterNot { journey ->
            journey.mode == VehicleMode.BUS &&
                stationBase.isNotEmpty() &&
                journey.destination.trim().startsWith(stationBase, ignoreCase = true)
        }
        .sortedBy { departureEpoch(it.expected ?: it.departure) ?: Long.MAX_VALUE }
    val shownDepartures = if (showAllDepartures) visible else visible.take(5)

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Compact search bar + Nearby
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                    leadingIcon = {
                        SignalGlyph("search", Modifier.size(18.dp), SignalMuted)
                    },
                    placeholder = { Text("Search station or stop") },
                    trailingIcon = if (query.isNotEmpty()) {
                        { ClearTextButton(onClearQuery) }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                )
                OutlinedButton(
                    onClick = onNearby,
                    enabled = !nearbyLoading,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.height(54.dp),
                ) {
                    Text(if (nearbyLoading) "…" else "Nearby", maxLines = 1)
                }
            }
        }
        if (nearby.isNotEmpty() && query.isBlank()) {
            val closest = nearby.first()
            val restNearby = nearby.drop(1)
            val isApproximate = nearbyLocationInfo?.isApproximate == true
            val isRecentLocation = (nearbyLocationInfo?.ageMs ?: 0L) > 60_000L
            item {
                AnimatedVisibility(visible = nearby.isNotEmpty() && query.isBlank()) {
                    Column(
                        modifier = Modifier.fillMaxWidth().animateContentSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isApproximate || isRecentLocation) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = SignalAmber.copy(alpha = 0.14f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, SignalAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp)),
                            ) {
                                Row(
                                    Modifier.padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        if (isApproximate) {
                                            Text(
                                                "Approximate location — choose your stop",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = SignalInk,
                                            )
                                        }
                                        if (isRecentLocation) {
                                            Text(
                                                "Using recent location — tap Nearby to refresh",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = SignalMuted,
                                            )
                                        }
                                    }
                                    if (isApproximate) {
                                        TextButton(
                                            onClick = onRequestPreciseLocation,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                "Use precise location",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        NearbyHighlightCard(
                            stop = closest,
                            isActiveStation = closest.id == station.id,
                            approximate = isApproximate,
                            onClick = { onSelectStop(closest) },
                        )
                        if (restNearby.isNotEmpty()) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                            ) {
                                Column {
                                    Text(
                                        "Other nearby hubs & stops",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SignalMuted,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    )
                                    restNearby.forEach { stop ->
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                                        SuggestionRow(stop, approximate = isApproximate) { onSelectStop(stop) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (query.isNotBlank()) {
            itemsIndexed(matches.take(5), key = { index, stop -> "${stop.id}:$index" }) { _, stop ->
                SuggestionRow(stop) {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    onSelectStop(stop)
                }
            }
        }

        // My saved routes section (always visible on Home)
        if (query.isBlank()) {
            item {
                Column(
                    modifier = Modifier.animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "My routes",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = SignalInk,
                            modifier = Modifier.weight(1f),
                        )
                        if (savedCommutes.isNotEmpty()) {
                            Text(
                                if (managingRoutes) "Done" else "Edit",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = SignalPrimary,
                                modifier = Modifier
                                    .clickable { managingRoutes = !managingRoutes }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (savedCommutes.size < 8) {
                            Text(
                                "+ Add",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = SignalPrimary,
                                modifier = Modifier
                                    .clickable(onClick = onAddCommute)
                                    .padding(start = 8.dp, top = 2.dp, bottom = 2.dp),
                            )
                        }
                    }

                    if (savedCommutes.isEmpty()) {
                        Surface(
                            onClick = onAddCommute,
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainer),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    SignalGlyph("plus", Modifier.size(18.dp), SignalPrimary)
                                }
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Save your daily route",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SignalInk,
                                    )
                                    Text(
                                        "Pin Home → Work for one-tap trips with Opal fares",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SignalMuted,
                                    )
                                }
                            }
                        }
                    } else {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(savedCommutes.take(8), key = { idx, item -> "${item.id}:$idx" }) { _, commute ->
                                Surface(
                                    onClick = { if (!managingRoutes) onOpenCommute(commute) },
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .width(210.dp)
                                        .border(
                                            1.dp,
                                            MaterialTheme.colorScheme.outlineVariant,
                                            RoundedCornerShape(16.dp),
                                        ),
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                commute.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = FontWeight.Bold,
                                                color = SignalInk,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                "${commute.origin.name.substringBefore(',')} → ${commute.destination.name.substringBefore(',')}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SignalMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (managingRoutes) {
                                            Text(
                                                "×",
                                                fontSize = 18.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = SignalRed,
                                                modifier = Modifier
                                                    .clickable { onRemoveCommute(commute.id) }
                                                    .padding(4.dp),
                                            )
                                        } else {
                                            Text("→", color = SignalPrimary, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Compact quick actions row
            item {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HomeQuickAction(
                        label = "Plan trip",
                        glyph = "route",
                        onClick = onAddCommute,
                        modifier = Modifier.weight(1f),
                    )
                    HomeQuickAction(
                        label = "Live map",
                        glyph = "pin",
                        onClick = onOpenLiveMap,
                        modifier = Modifier.weight(1f),
                    )
                    HomeQuickAction(
                        label = "Timetable",
                        glyph = "clock",
                        onClick = onOpenTimetable,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Saved trip disruption card (when Journey alerts toggle is on and matching alerts exist)
            if (savedTripAlerts.isNotEmpty()) {
                item {
                    val topAlert = savedTripAlerts.first()
                    Surface(
                        onClick = onOpenAlerts,
                        shape = RoundedCornerShape(14.dp),
                        color = SignalAmber.copy(alpha = 0.12f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, SignalAmber.copy(alpha = 0.45f), RoundedCornerShape(14.dp)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SignalAmber),
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "Saved trip alert (${savedTripAlerts.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = SignalInk,
                                )
                                Text(
                                    cleanRiderLabel(topAlert.title, "Disruption on your saved route"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SignalMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text("View →", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = SignalPrimary)
                        }
                    }
                }
            }

            // Active alerts strip (compact 1-line link)
            item {
                AnimatedVisibility(visible = alertCount > 0) {
                    Surface(
                        onClick = onOpenAlerts,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                    ) {
                        Row(
                            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(SignalAmber),
                            )
                            Text(
                                "$alertCount active service ${if (alertCount == 1) "alert" else "alerts"}",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = SignalInk,
                                modifier = Modifier.weight(1f),
                            )
                            Text("View →", style = MaterialTheme.typography.labelSmall, color = SignalMuted)
                        }
                    }
                }
            }
        }

        if (homeStation != null && homeStation.id.isNotBlank() && homeStation.id != station.id && query.isBlank()) {
            item {
                val homeLabel = cleanRiderLabel(homeStation.name.substringBefore(','), "Home")
                FilterChip(
                    selected = false,
                    onClick = onReturnToHome,
                    leadingIcon = {
                        SignalGlyph("home", Modifier.size(15.dp), SignalPrimary)
                    },
                    label = { Text("Home: $homeLabel", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = signalFilterChipColors(),
                )
            }
        }

        if (station.id.isEmpty()) {
            item {
                AnimatedVisibility(visible = station.id.isEmpty()) {
                    Column {
                        Spacer(Modifier.height(4.dp))
                        EmptyNote(
                            title = "Choose a home station",
                            body = "Search above, use your location, or pick a popular Sydney station below.",
                        )
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            popularStations.forEach { stop ->
                                FilterChip(
                                    selected = false,
                                    onClick = { onSelectStop(stop) },
                                    label = { Text(stop.name) },
                                    colors = signalFilterChipColors(),
                                )
                            }
                        }
                    }
                }
            }
            return@LazyColumn
        }

        // Next departures heading
        item {
            val stationMode = stopGlyphMode(station)
            val stationTitle = cleanRiderLabel(station.name.substringBefore(','), "Station")
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    SignalGlyph(
                        name = modeGlyphName(stationMode),
                        modifier = Modifier.size(20.dp),
                        tint = SignalPrimary,
                        contentDescription = modeContentDescription(stationMode),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Next from $stationTitle",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SignalInk,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val isTrulyLive = !departuresFromCache && error == null && lastFetchedAt != null
                        val savedTimeLabel = lastFetchedAt?.let {
                            riderTime(Instant.ofEpochMilli(it).toString(), twelve, "")
                        }?.takeIf { it.isNotBlank() }
                        val dotColor = when {
                            isTrulyLive -> SignalLiveGreen
                            departuresFromCache || error != null -> SignalAmber
                            else -> MaterialTheme.colorScheme.outline
                        }
                        PulsingLiveDot(color = dotColor, active = isTrulyLive)
                        Spacer(Modifier.width(6.dp))
                        val nextUp = visible.firstOrNull {
                            !it.status.equals("Cancelled", true) &&
                                departureCountdown(it.expected ?: it.departure, now) != "Departed"
                        }
                        val summary = when {
                            isTrulyLive && nextUp != null -> {
                                val nextTime = nextUp.expected ?: nextUp.departure
                                val nextCd = departureCountdown(nextTime, now)
                                    ?.replace("Departs in ", "in ")
                                    ?.replace(" min", "m")
                                    ?.replace("Due now", "now")
                                    .orEmpty()
                                val nextPlat = formatPlatform(nextUp.platform, nextUp.mode.name.lowercase())
                                val code = extractLineCode(nextUp.line, nextUp.mode.name.lowercase())
                                listOfNotNull(
                                    "Live",
                                    "Next $code $nextCd".trim().takeIf { nextCd.isNotEmpty() },
                                    nextPlat,
                                ).joinToString(" · ")
                            }
                            isTrulyLive -> "Live departures"
                            departuresFromCache -> if (savedTimeLabel != null) "Updating · saved $savedTimeLabel" else "Updating…"
                            error != null -> if (savedTimeLabel != null) "Saved at $savedTimeLabel" else "Offline"
                            else -> "Checking live times…"
                        }
                        Text(
                            summary,
                            color = SignalMuted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (visible.size > 5) {
                    Text(
                        if (showAllDepartures) "Show less" else "See all (${visible.size})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = SignalPrimary,
                        modifier = Modifier
                            .clickable { showAllDepartures = !showAllDepartures }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            }
        }

        // Mode filter chips (only show modes that exist at this station)
        if (availableModes.size > 1) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = mode == null,
                            onClick = { mode = null },
                            label = { Text("All") },
                            colors = signalFilterChipColors(),
                        )
                    }
                    val orderedModes = listOf(
                        VehicleMode.TRAIN to "Trains",
                        VehicleMode.METRO to "Metro",
                        VehicleMode.LIGHT_RAIL to "Light rail",
                        VehicleMode.BUS to "Buses",
                        VehicleMode.FERRY to "Ferries",
                    )
                    orderedModes.forEach { (value, label) ->
                        if (value in availableModes) {
                            item {
                                FilterChip(
                                    selected = mode == value,
                                    onClick = { mode = value },
                                    leadingIcon = {
                                        SignalGlyph(
                                            name = modeGlyphName(value),
                                            modifier = Modifier.size(16.dp),
                                            tint = if (mode == value) MaterialTheme.colorScheme.onPrimary else SignalInk,
                                            contentDescription = modeContentDescription(value),
                                        )
                                    },
                                    label = { Text(label) },
                                    colors = signalFilterChipColors(),
                                )
                            }
                        }
                    }
                }
            }
        }

        if (error != null && visible.isEmpty()) {
            item {
                OfflineStateCard(
                    title = "Can't load departures",
                    message = error,
                    onRetry = onRetry,
                    secondaryLabel = "Saved timetables",
                    onSecondary = onOpenSaved,
                )
            }
        } else if (error != null && visible.isNotEmpty()) {
            item {
                InlineRetryBanner(
                    message = "Showing last saved times · $error",
                    onRetry = onRetry,
                )
            }
        }

        // NightRide / nearby street bus fallback when no trains are running soon (only for train/metro stations)
        val stationGlyphMode = stopGlyphMode(station)
        val isTrainOrMetroStation = station.mode == VehicleMode.TRAIN ||
            station.mode == VehicleMode.METRO ||
            VehicleMode.TRAIN in station.modes ||
            VehicleMode.METRO in station.modes ||
            stationGlyphMode == VehicleMode.TRAIN ||
            stationGlyphMode == VehicleMode.METRO
        val nextRailEpoch = departures
            .filter { it.mode == VehicleMode.TRAIN || it.mode == VehicleMode.METRO }
            .mapNotNull { departureEpoch(it.expected ?: it.departure) }
            .filter { it >= now - 60_000L }
            .minOrNull()
        val noTrainsOrMetroSoon = nextRailEpoch == null || (nextRailEpoch - now) > 45 * 60_000L
        if (isTrainOrMetroStation && noTrainsOrMetroSoon && nearbyBusDepartures.isNotEmpty() && (mode == null || mode == VehicleMode.TRAIN || mode == VehicleMode.BUS)) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                ) {
                    Column {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(SignalAmber),
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    "No trains running soon",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = SignalInk,
                                )
                                Text(
                                    "Nearby buses & NightRide services",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SignalMuted,
                                )
                            }
                        }
                        nearbyBusDepartures.take(if (showAllDepartures) 8 else 3).forEachIndexed { idx, bus ->
                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                            StationBoardRow(
                                journey = bus,
                                clock = now,
                                onClick = { if (isTrackable(bus)) onTrackJourney(bus) else onOpenJourney(bus) },
                            )
                        }
                    }
                }
            }
        }

        if (isLoading && departures.isEmpty()) {
            item {
                Text("Finding the next services…", color = SignalMuted, modifier = Modifier.padding(vertical = 8.dp))
            }
        }

        if (visible.isEmpty() && !isLoading && error == null) {
            item {
                if (departures.isNotEmpty()) {
                    EmptyNote(
                        "No upcoming departures",
                        "All saved departures have already left. Retry when online for current services.",
                    )
                } else {
                    EmptyNote("No departures found", "Try another transport mode or station.")
                }
            }
        }

        if (shownDepartures.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                ) {
                    Column {
                        shownDepartures.forEachIndexed { idx, journey ->
                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                            StationBoardRow(
                                journey = journey,
                                clock = now,
                                onClick = { if (isTrackable(journey)) onTrackJourney(journey) else onOpenJourney(journey) },
                            )
                        }
                        if (!showAllDepartures && visible.size > 5) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable { showAllDepartures = true }
                                    .padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    "Show ${visible.size - 5} more departures",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = SignalPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Text(
                "Times and positions can change. Check platform displays before boarding.",
                style = MaterialTheme.typography.labelSmall,
                color = SignalMuted,
                modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
            )
        }
    }
}

@Composable
private fun HomeQuickAction(
    label: String,
    glyph: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
    ) {
        Column(
            Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SignalGlyph(glyph, Modifier.size(19.dp), SignalPrimary)
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = SignalInk,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StationBoardRow(
    journey: Journey,
    clock: Long,
    onClick: () -> Unit,
) {
    val twelve = LocalTwelveHourClock.current
    val time = journey.expected ?: journey.departure
    val isCancelled = journey.status.equals("Cancelled", true)
    val rawCountdown = if (isCancelled) null else departureCountdown(time, clock)
    val shortCountdown = when {
        isCancelled -> "—"
        rawCountdown == null -> riderTime(time, twelve)
        rawCountdown == "Due now" -> "Now"
        rawCountdown == "Departed" -> "Left"
        rawCountdown.startsWith("Departs in ") -> rawCountdown.removePrefix("Departs in ").replace(" min", "m")
        else -> rawCountdown
    }
    val modeName = journey.mode.name.lowercase()
    val platformLabel = formatPlatform(journey.platform, modeName)
    val statusLower = journey.status.lowercase()
    val isDeparted = rawCountdown == "Departed"
    val plannedEpoch = departureEpoch(journey.departure)
    val expectedEpoch = departureEpoch(journey.expected)
    val delayMinutes = if (plannedEpoch != null && expectedEpoch != null) {
        ((expectedEpoch - plannedEpoch) / 60_000L).toInt()
    } else 0
    val isDelayed = !isCancelled && !isDeparted && delayMinutes >= 1
    val isEarly = !isCancelled && !isDeparted && delayMinutes <= -1
    val isLive = !isCancelled && !isDeparted && (statusLower.contains("live") || statusLower.contains("on time") || isDelayed || isEarly)
    val statusColor = when {
        isCancelled -> SignalRed
        isDeparted -> SignalMuted
        isDelayed || statusLower.contains("late") || statusLower.contains("delay") -> SignalAmber
        isLive -> SignalLiveGreen
        else -> SignalMuted
    }
    val statusText = when {
        isCancelled -> "Cancelled"
        isDeparted -> "Departed"
        isDelayed -> "+${delayMinutes}m late"
        isEarly -> "${-delayMinutes}m early"
        statusLower.contains("late") || statusLower.contains("delay") -> journey.status
        isLive -> "On time"
        else -> journey.status.ifBlank { "Scheduled" }
    }
    val rawDestination = cleanRiderLabel(
        journey.destination.substringBefore(','),
        extractLineCode(journey.line, modeName),
    )
    val viaParts = remember(rawDestination) {
        val idx = rawDestination.indexOf(" via ", ignoreCase = true)
        if (idx > 0) {
            rawDestination.substring(0, idx).trim() to rawDestination.substring(idx + 1).trim()
        } else {
            rawDestination to null
        }
    }
    val stopCountLabel = if (journey.calls.size > 2) "${journey.calls.size} stops" else null
    val subtitleText = buildList {
        viaParts.second?.let { add(it) } ?: add(cleanSubtitle(journey.line, journey.destination, modeName))
        stopCountLabel?.let { add(it) }
    }.joinToString(" · ")

    Row(
        Modifier
            .fillMaxWidth()
            .animateContentSize()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModeBadge(journey.line, modeName)
        Column(
            modifier = Modifier.weight(1f).widthIn(min = 96.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                viaParts.first,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = SignalInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    subtitleText,
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (!journey.occupancy.isNullOrBlank()) {
                    OccupancyBars(journey.occupancy)
                }
            }
        }
        if (platformLabel != null) {
            Text(
                platformLabel,
                modifier = Modifier
                    .widthIn(max = 104.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(7.dp))
                    .padding(horizontal = 7.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = SignalInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
        Column(
            horizontalAlignment = Alignment.End,
            modifier = Modifier.widthIn(min = 64.dp),
        ) {
            Text(
                shortCountdown,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = if (isCancelled) SignalRed else SignalInk,
                maxLines = 1,
                softWrap = false,
            )
            if (rawCountdown != null && !isCancelled) {
                Text(
                    riderTime(time, twelve),
                    fontSize = 10.sp,
                    color = SignalMuted,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isLive) {
                    PulsingLiveDot(color = SignalLiveGreen, active = true, sizeDp = 5)
                }
                Text(
                    statusText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Planner & Compare Journeys
// -----------------------------------------------------------------------------

@Composable
fun PlannerScreen(
    origin: Stop?,
    destination: Stop?,
    originQuery: String,
    destinationQuery: String,
    originMatches: List<Stop>,
    destinationMatches: List<Stop>,
    onOriginQueryChange: (String) -> Unit,
    onClearOriginQuery: () -> Unit = { onOriginQueryChange("") },
    onDestinationQueryChange: (String) -> Unit,
    onClearDestinationQuery: () -> Unit = { onDestinationQueryChange("") },
    onSelectOrigin: (Stop) -> Unit,
    onSelectDestination: (Stop) -> Unit,
    onSwap: () -> Unit,
    onPlan: () -> Unit,
    isLoading: Boolean,
    error: String?,
    departureDate: String? = null,
    departureTime: String? = null,
    arriveBy: Boolean = false,
    onScheduleChange: (String?, String?, Boolean) -> Unit = { _, _, _ -> },
    onSeftonLive: () -> Unit = {},
    isCommuteSaved: Boolean = false,
    onSaveCommute: () -> Unit = {},
) {
    val context = LocalContext.current
    val calendar = Calendar.getInstance()
    val launchTimePicker = { enableArriveByOnPick: Boolean ->
        val selected = runCatching { LocalTime.parse(departureTime) }.getOrNull()
        android.app.TimePickerDialog(
            context,
            { _, hour, minute ->
                onScheduleChange(
                    departureDate,
                    String.format(Locale.ROOT, "%02d:%02d", hour, minute),
                    if (enableArriveByOnPick) true else arriveBy,
                )
            },
            selected?.hour ?: calendar.get(Calendar.HOUR_OF_DAY),
            selected?.minute ?: calendar.get(Calendar.MINUTE),
            android.text.format.DateFormat.is24HourFormat(context),
        ).show()
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Stacked From / To card with inline Swap button
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StationInput("From", originQuery, originMatches, onOriginQueryChange, onClearOriginQuery, onSelectOrigin)
                            StationInput("To", destinationQuery, destinationMatches, onDestinationQueryChange, onClearDestinationQuery, onSelectDestination)
                        }
                        Surface(
                            onClick = onSwap,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .size(42.dp)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                                .semantics { contentDescription = "Swap stations" },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text("⇅", fontWeight = FontWeight.Bold, color = SignalInk, fontSize = 18.sp)
                            }
                        }
                    }
                }
            }
        }

        // When card
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("When", fontWeight = FontWeight.SemiBold, color = SignalInk, modifier = Modifier.weight(1f))
                        if (departureDate != null || departureTime != null || arriveBy) {
                            TextButton(
                                onClick = { onScheduleChange(null, null, false) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("Leave now", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                val selected = runCatching { LocalDate.parse(departureDate) }.getOrNull()
                                android.app.DatePickerDialog(
                                    context,
                                    { _, year, month, day ->
                                        onScheduleChange(
                                            String.format(Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day),
                                            departureTime,
                                            arriveBy,
                                        )
                                    },
                                    selected?.year ?: calendar.get(Calendar.YEAR),
                                    selected?.monthValue?.minus(1) ?: calendar.get(Calendar.MONTH),
                                    selected?.dayOfMonth ?: calendar.get(Calendar.DAY_OF_MONTH),
                                ).show()
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(departureDate ?: "Today")
                        }
                        OutlinedButton(
                            onClick = { launchTimePicker(false) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(departureTime ?: "Now")
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Arrive by", Modifier.weight(1f), color = SignalInk)
                        Switch(
                            checked = arriveBy,
                            onCheckedChange = { checked ->
                                if (checked && departureTime == null) {
                                    launchTimePicker(true)
                                } else {
                                    onScheduleChange(departureDate, departureTime, checked)
                                }
                            },
                        )
                    }
                }
            }
        }

        item {
            Button(
                onClick = onPlan,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                enabled = !isLoading,
                shape = RoundedCornerShape(14.dp),
            ) {
                Text(if (isLoading) "Finding routes…" else "Find a trip", fontWeight = FontWeight.SemiBold)
            }
        }

        if (origin != null && destination != null && origin.id != destination.id) {
            item {
                OutlinedButton(
                    onClick = onSaveCommute,
                    enabled = !isCommuteSaved,
                    modifier = Modifier.fillMaxWidth().height(46.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(
                        if (isCommuteSaved) "Saved in My routes" else "Save to My routes",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        if (error != null) item { ErrorNote(error) }

        item {
            QuickRouteCard("Sefton to Central", "Track a direct train live", "pin", onSeftonLive)
        }
    }
}

@Composable
fun JourneyResultsScreen(
    origin: Stop?,
    destination: Stop?,
    journeys: List<Journey>,
    isLoading: Boolean,
    error: String?,
    onOpenJourney: (Journey) -> Unit,
    onTrackJourney: (Journey) -> Unit,
    onEdit: () -> Unit,
    onRetry: () -> Unit = {},
    isCommuteSaved: Boolean = false,
    onSaveCommute: () -> Unit = {},
) {
    val now = rememberDepartureClock()
    val (upcoming, previous) = journeys.partition {
        (departureEpoch(it.expected ?: it.departure) ?: now) >= now - 60_000 && !it.status.equals("Cancelled", true)
    }
    val fastest = upcoming.filter { it.durationMinutes != null }.minByOrNull { it.durationMinutes!! }
        ?: upcoming.filter { departureEpoch(it.arrival) != null }.minByOrNull { departureEpoch(it.arrival)!! }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${origin?.name ?: "Origin"}  →  ${destination?.name ?: "Destination"}",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onEdit) { Text("Edit") }
            }
        }
        if (origin != null && destination != null && origin.id != destination.id) {
            item {
                OutlinedButton(
                    onClick = onSaveCommute,
                    enabled = !isCommuteSaved,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        if (isCommuteSaved) "Route saved" else "Save route",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
        if (error != null && journeys.isEmpty()) {
            item {
                OfflineStateCard(
                    title = "Couldn't load journeys",
                    message = error,
                    onRetry = onRetry,
                    secondaryLabel = "Edit trip",
                    onSecondary = onEdit,
                )
            }
        } else if (error != null && journeys.isNotEmpty()) {
            item { InlineRetryBanner(message = error, onRetry = onRetry) }
        }
        if (isLoading && journeys.isEmpty()) item { Text("Finding available journeys…", color = SignalMuted) }
        if (!isLoading && journeys.isEmpty() && error == null) {
            item { EmptyNote("No journeys found", "Change the time or stations and try again.") }
        }
        itemsIndexed(upcoming + previous, key = { index, journey -> "${journey.id}:$index" }) { _, journey ->
            JourneyCompareCard(
                journey = journey,
                isFastest = journey === fastest,
                onTrack = { onTrackJourney(journey) },
                onDetails = { onOpenJourney(journey) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JourneyCompareCard(
    journey: Journey,
    isFastest: Boolean,
    onTrack: () -> Unit,
    onDetails: () -> Unit,
) {
    val twelve = LocalTwelveHourClock.current
    val legs = journey.legs.filter { it.mode != "walk" }
        .ifEmpty { listOf(JourneyLeg(journey.mode.name.lowercase(), journey.line)) }
    val isDirect = legs.size <= 1
    val viaMetro = legs.any {
        it.mode.equals("metro", ignoreCase = true) ||
            extractLineCode(it.line, it.mode).equals("M1", ignoreCase = true)
    }
    val dep = riderTime(journey.expected ?: journey.departure, twelve)
    val arr = journey.arrival?.let { riderTime(it, twelve) }
    val isCancelled = journey.status.equals("Cancelled", true)
    val statusLower = journey.status.lowercase()
    val statusColor = when {
        isCancelled -> SignalRed
        statusLower.contains("late") || statusLower.contains("delay") -> SignalAmber
        statusLower.contains("live") || statusLower.contains("on time") -> SignalLiveGreen
        else -> SignalMuted
    }
    val statusLabel = when {
        isCancelled -> "Cancelled"
        statusLower.contains("late") || statusLower.contains("delay") -> journey.status
        statusLower.contains("live") || statusLower.contains("on time") -> "Live"
        else -> journey.status.ifBlank { "Scheduled" }
    }
    val fareText = journey.fare?.let { fare ->
        val amount = "$" + String.format(Locale.ROOT, "%.2f", fare)
        val period = when (journey.isPeak) {
            true -> " peak"
            false -> " off-peak"
            null -> ""
        }
        "$amount$period"
    }

    Surface(
        onClick = onTrack,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .border(
                width = if (isFastest) 1.5.dp else 1.dp,
                color = if (isFastest) SignalPrimary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Top row: times + duration & Opal fare
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (arr != null) "$dep → $arr" else dep,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = SignalInk,
                    modifier = Modifier.weight(1f),
                )
                Column(horizontalAlignment = Alignment.End) {
                    journey.durationMinutes?.let {
                        Text(
                            "$it min",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = SignalInk,
                        )
                    }
                    if (fareText != null) {
                        Text(
                            fareText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = SignalMuted,
                        )
                    }
                }
            }

            // Badges + smart tags + status dot
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                legs.take(4).forEachIndexed { idx, leg ->
                    if (idx > 0) Text("›", color = SignalMuted, fontWeight = FontWeight.Bold)
                    ModeBadge(leg.line, leg.mode)
                }
                if (legs.size > 4) Tag("+${legs.size - 4}")
                if (isFastest) Tag("Fastest")
                if (isDirect) Tag("Direct")
                if (viaMetro) {
                    Text(
                        "Via Metro",
                        Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .background(Color(0xFF168388).copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 3.dp),
                        color = Color(0xFF168388),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.align(Alignment.CenterVertically),
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(statusColor))
                    Text(statusLabel, style = MaterialTheme.typography.labelSmall, color = statusColor, fontWeight = FontWeight.SemiBold)
                }
            }

            // Transfer summary box (.jc-transfer style)
            if (legs.size > 1) {
                val transferCall = journey.calls.firstOrNull { it.isTransfer }
                val firstLeg = legs.first()
                val secondLeg = legs[1]
                val transferStop = cleanRiderLabel(
                    transferCall?.stop?.name?.substringBefore(',')
                        ?: firstLeg.to?.substringBefore(','),
                    "interchange",
                )
                val arrPlat = formatPlatform(transferCall?.arrivalPlatform ?: firstLeg.arrivalPlatform, firstLeg.mode)
                val depPlat = formatPlatform(transferCall?.departurePlatform ?: transferCall?.platform, secondLeg.mode)
                val detail = buildString {
                    append("Change at ").append(transferStop)
                    if (arrPlat != null || depPlat != null) {
                        append(" · ")
                        append(extractLineCode(firstLeg.line, firstLeg.mode))
                        if (arrPlat != null) append(" ").append(arrPlat)
                        append(" → ")
                        append(extractLineCode(secondLeg.line, secondLeg.mode))
                        if (depPlat != null) append(" ").append(depPlat)
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                        .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                ) {
                    Text(detail, style = MaterialTheme.typography.labelSmall, color = SignalInk)
                }
            } else {
                val plat = formatPlatform(journey.platform, journey.mode.name)
                if (plat != null) {
                    Text(plat, style = MaterialTheme.typography.labelSmall, color = SignalMuted)
                }
            }

            // Action row
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isTrackable(journey)) {
                    Button(
                        onClick = onTrack,
                        shape = RoundedCornerShape(11.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(36.dp),
                    ) {
                        Text("Track live", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onDetails,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    Text("Details", fontSize = 12.sp, color = SignalMuted)
                }
            }
        }
    }
}

// -----------------------------------------------------------------------------
// Service / Journey Details screen
// -----------------------------------------------------------------------------

@Composable
fun ServiceDetailsScreen(
    journey: Journey,
    isSaved: Boolean,
    onTrack: () -> Unit,
    onSave: () -> Unit,
    lastRefreshedAt: Long? = null,
    refreshError: String? = null,
) {
    val legs = journey.legs.filter { it.mode != "walk" }
    val hasTransfer = legs.size > 1
    val twelve = LocalTwelveHourClock.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Summary card with all leg badges + proper operator label
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(18.dp)),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (legs.isNotEmpty()) {
                            legs.take(4).forEachIndexed { idx, leg ->
                                if (idx > 0) Text("›", color = SignalMuted, fontWeight = FontWeight.Bold)
                                ModeBadge(leg.line, leg.mode)
                            }
                        } else {
                            ModeBadge(journey.line, journey.mode.name)
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            friendlyModeLabel(journey.line, journey.mode.name),
                            style = MaterialTheme.typography.labelMedium,
                            color = SignalMuted,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        cleanRiderLabel(journey.destination.substringBefore(','), extractLineCode(journey.line, journey.mode.name)),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = SignalInk,
                    )
                    val depText = riderTime(journey.expected ?: journey.departure, twelve, "time unavailable")
                    val arrText = journey.arrival?.let { riderTime(it, twelve) }
                    val platText = formatPlatform(journey.platform, journey.mode.name)
                    Text(
                        listOfNotNull(
                            if (arrText != null) "$depText → $arrText" else "Departs $depText",
                            journey.durationMinutes?.let { "$it min" },
                            platText,
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = SignalMuted,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Tag(journey.status.ifBlank { "Scheduled" })
                        if (!journey.occupancy.isNullOrBlank()) OccupancyBars(journey.occupancy)
                    }
                    if (lastRefreshedAt != null) {
                        val updatedLabel = riderTime(Instant.ofEpochMilli(lastRefreshedAt).toString(), twelve, "")
                        if (updatedLabel.isNotBlank()) {
                            Text(
                                "Updated $updatedLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = SignalMuted,
                            )
                        }
                    }
                    if (!refreshError.isNullOrBlank()) {
                        Text(
                            refreshError,
                            style = MaterialTheme.typography.labelSmall,
                            color = SignalAmber,
                        )
                    }
                }
            }
        }

        // Actions
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isTrackable(journey)) {
                    Button(
                        onClick = onTrack,
                        modifier = Modifier.weight(1f).height(46.dp),
                        shape = RoundedCornerShape(13.dp),
                    ) {
                        Text(if (hasTransfer) "Track live" else "Open live map", fontWeight = FontWeight.SemiBold)
                    }
                }
                OutlinedButton(
                    onClick = onSave,
                    modifier = Modifier.weight(1f).height(46.dp),
                    shape = RoundedCornerShape(13.dp),
                ) {
                    Text(if (isSaved) "Saved" else "Save trip")
                }
            }
        }

        // Redesigned Journey legs cards with left 4dp TfNSW accent bar & transfer pills
        if (hasTransfer) {
            item {
                Text(
                    "JOURNEY LEGS",
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalMuted,
                    fontWeight = FontWeight.Bold,
                )
            }
            itemsIndexed(legs) { idx, leg ->
                val (lineBg, _) = officialLineColors(leg.line, leg.mode)
                val originStop = cleanRiderLabel(leg.from?.substringBefore(','))
                val destStop = cleanRiderLabel(leg.to?.substringBefore(','))
                val depTime = leg.departure?.let { riderTime(it, twelve) }.orEmpty()
                val arrTime = leg.arrival?.let { riderTime(it, twelve) }.orEmpty()
                val originPlat = if (idx == 0) formatPlatform(journey.platform, leg.mode) else {
                    val prevTransfer = journey.calls.firstOrNull { it.isTransfer && it.transferToLine?.equals(leg.line, true) == true }
                    formatPlatform(prevTransfer?.departurePlatform ?: prevTransfer?.platform, leg.mode)
                }
                val destPlat = formatPlatform(leg.arrivalPlatform, leg.mode)

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)),
                ) {
                    Row(Modifier.height(IntrinsicSize.Min)) {
                        Box(
                            Modifier
                                .width(4.dp)
                                .fillMaxHeight()
                                .background(lineBg),
                        )
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ModeBadge(leg.line, leg.mode)
                                Text(
                                    friendlyModeLabel(leg.line, leg.mode),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = SignalMuted,
                                    modifier = Modifier.weight(1f),
                                )
                                if (depTime.isNotBlank() || arrTime.isNotBlank()) {
                                    Text(
                                        listOfNotNull(depTime.takeIf(String::isNotBlank), arrTime.takeIf(String::isNotBlank)).joinToString(" → "),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = SignalInk,
                                    )
                                }
                            }
                            if (originStop.isNotBlank()) {
                                LegStopLine(originStop, originPlat)
                            }
                            if (destStop.isNotBlank()) {
                                LegStopLine(destStop, destPlat)
                            }
                        }
                    }
                }

                // Transfer pill between legs
                if (idx < legs.lastIndex) {
                    val nextLeg = legs[idx + 1]
                    val transferStop = destStop.ifBlank { nextLeg.from?.substringBefore(',').orEmpty() }
                    val transferCall = journey.calls.firstOrNull {
                        it.isTransfer && (transferStop.isBlank() || it.stop.name.contains(transferStop, true))
                    }
                    val arrPlat = formatPlatform(transferCall?.arrivalPlatform ?: leg.arrivalPlatform, leg.mode)
                    val depPlat = formatPlatform(transferCall?.departurePlatform ?: transferCall?.platform, nextLeg.mode)

                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            buildString {
                                append("Change at ").append(transferStop.ifBlank { "interchange" })
                                if (arrPlat != null) append(" · ").append(arrPlat)
                                append(" →")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = SignalInk,
                        )
                        ModeBadge(nextLeg.line, nextLeg.mode)
                        if (depPlat != null) {
                            Text(
                                depPlat,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = SignalInk,
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }

        // All stops list
        item {
            Text(
                "ALL STOPS",
                style = MaterialTheme.typography.labelSmall,
                color = SignalMuted,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        itemsIndexed(journey.calls, key = { index, call -> "${journey.id}:${call.stop.id}:$index" }) { _, call ->
            StopRow(call, journey.mode.name)
        }
        if (journey.calls.isEmpty()) {
            item { EmptyNote("Stop details unavailable", "The source did not provide a stop list for this service.") }
        }
    }
}

@Composable
private fun LegStopLine(name: String, platform: String?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = SignalInk,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (platform != null) {
            Text(
                platform,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = SignalInk,
            )
        }
    }
}

// -----------------------------------------------------------------------------
// Saved, Timetable, Alerts, Settings, About
// -----------------------------------------------------------------------------

@Composable
fun SavedScreen(
    timetables: List<Timetable>,
    journeys: List<Journey>,
    onOpenTimetable: (Timetable) -> Unit,
    onOpenJourney: (Journey) -> Unit,
    onRemoveTimetable: (Timetable) -> Unit,
    onRemoveJourney: (Journey) -> Unit,
) {
    val sydneyZone = ZoneId.of("Australia/Sydney")
    val today = remember { LocalDate.now(sydneyZone).toString() }
    val twelve = LocalTwelveHourClock.current

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Your offline timetables and favourite trips", color = SignalMuted, style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text("Saved timetables", style = MaterialTheme.typography.labelMedium, color = SignalMuted, fontWeight = FontWeight.SemiBold)
        }
        if (timetables.isEmpty()) {
            item { EmptyNote("No saved timetables", "Open a station timetable and save it for offline use.") }
        }
        itemsIndexed(
            timetables,
            key = { index, timetable ->
                val effectiveId = timetable.requestedStationId?.takeIf { it.isNotBlank() } ?: timetable.station.id
                "${effectiveId}:${timetable.date}:$index"
            },
        ) { _, timetable ->
            SavedItem(
                title = timetable.station.name,
                subtitle = "${timetable.date} · ${timetable.journeys.size} services · available offline",
                badge = "Offline",
                onClick = { onOpenTimetable(timetable) },
                onRemove = { onRemoveTimetable(timetable) },
            )
        }
        item {
            Text(
                "Favourite trips",
                style = MaterialTheme.typography.labelMedium,
                color = SignalMuted,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
        if (journeys.isEmpty()) {
            item { EmptyNote("No favourite services", "Save a service to keep it close at hand.") }
        }
        itemsIndexed(journeys, key = { index, journey -> "fav:${journeyFavoriteKey(journey)}:$index" }) { _, journey ->
            val lineCode = extractLineCode(journey.line, journey.mode.name)
            val destination = cleanRiderLabel(
                journey.destination.substringBefore(','),
                friendlyModeLabel(journey.line, journey.mode.name),
            )
            val serviceDate = journey.serviceDate?.takeIf { it.isNotBlank() }
                ?: journey.departure?.let { raw ->
                    runCatching { OffsetDateTime.parse(raw).atZoneSameInstant(sydneyZone).toLocalDate().toString() }.getOrNull()
                }
            val depTime = riderTime(journey.departure, twelve, "Time not listed")
            val timeWithDate = if (serviceDate != null && serviceDate != today) "$depTime ($serviceDate)" else depTime
            SavedItem(
                title = "$lineCode · $destination",
                subtitle = "$timeWithDate · ${journey.calls.size} stops",
                badge = friendlyModeLabel(journey.line, journey.mode.name),
                onClick = { onOpenJourney(journey) },
                onRemove = { onRemoveJourney(journey) },
            )
        }
    }
}

@Composable
fun TimetableScreen(
    timetable: Timetable?,
    isLoading: Boolean,
    error: String?,
    onSelectDate: (String) -> Unit,
    onOpenJourney: (Journey) -> Unit,
    onSave: () -> Unit,
    onBack: () -> Unit,
    isOffline: Boolean = false,
    onLoadLater: () -> Unit = {},
    onLoadEarlier: () -> Unit = {},
    loadingMore: Boolean = false,
) {
    val context = LocalContext.current
    val sydneyZone = ZoneId.of("Australia/Sydney")
    val today = remember { LocalDate.now(sydneyZone).toString() }
    val tomorrow = remember { LocalDate.now(sydneyZone).plusDays(1).toString() }
    val activeDate = timetable?.date?.takeIf { it.isNotBlank() } ?: today
    val rows = timetable?.journeys.orEmpty()
    val canSave = timetable != null && rows.isNotEmpty() && !isLoading && error == null && !isOffline
    val showEarlierOption = activeDate == today && timetable?.requestedTime != "00:00"
    val now = rememberDepartureClock()
    val displayRows = remember(rows, activeDate, today, timetable?.requestedTime, now) {
        if (activeDate == today && timetable?.requestedTime != "00:00") {
            rows.filter { (departureEpoch(it.expected ?: it.departure) ?: Long.MAX_VALUE) >= now - 60_000 }
        } else rows
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (timetable != null) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(timetable.station.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            if (isOffline) "Saved on this device · $activeDate" else "Scheduled services · $activeDate",
                            color = SignalMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (isOffline) Tag("OFFLINE")
                }
            }
        }
        item {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = activeDate == today,
                    onClick = { onSelectDate(today) },
                    label = { Text("Today") },
                    colors = signalFilterChipColors(),
                )
                FilterChip(
                    selected = activeDate == tomorrow,
                    onClick = { onSelectDate(tomorrow) },
                    label = { Text("Tomorrow") },
                    colors = signalFilterChipColors(),
                )
                OutlinedButton(
                    onClick = {
                        val parsed = runCatching { LocalDate.parse(activeDate) }.getOrNull() ?: LocalDate.now(sydneyZone)
                        android.app.DatePickerDialog(
                            context,
                            { _, year, month, day ->
                                onSelectDate(String.format(Locale.ROOT, "%04d-%02d-%02d", year, month + 1, day))
                            },
                            parsed.year,
                            parsed.monthValue - 1,
                            parsed.dayOfMonth,
                        ).show()
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(activeDate, maxLines = 1)
                }
            }
        }
        if (timetable != null && !isOffline) {
            item {
                OutlinedButton(
                    onClick = { if (canSave) onSave() },
                    enabled = canSave,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Save to this device")
                }
            }
        }
        if (error != null && rows.isEmpty()) {
            item {
                OfflineStateCard(
                    title = "Timetable unavailable",
                    message = error,
                    onRetry = { onSelectDate(timetable?.date ?: activeDate) },
                )
            }
        } else if (error != null && rows.isNotEmpty()) {
            item {
                InlineRetryBanner(
                    message = error,
                    onRetry = { onSelectDate(timetable?.date ?: activeDate) },
                )
            }
        }
        if (isLoading) item { Text("Loading the timetable…", color = SignalMuted) }
        if (rows.isEmpty() && !isLoading && error == null) {
            item { EmptyNote("No services listed", "Choose another date or check back later.") }
        }
        if (showEarlierOption && !isLoading) {
            item {
                OutlinedButton(
                    onClick = onLoadEarlier,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Show earlier today")
                }
            }
        }
        if (rows.isNotEmpty() && displayRows.isEmpty() && !isLoading) {
            item {
                EmptyNote(
                    "No more departures scheduled today",
                    if (showEarlierOption) "Tap \"Show earlier today\" above to view earlier services from midnight." else "Choose another date or check back later.",
                )
            }
        }
        if (displayRows.isNotEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
                ) {
                    Column {
                        displayRows.forEachIndexed { idx, journey ->
                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.6.dp)
                            StationBoardRow(journey = journey, clock = now, onClick = { onOpenJourney(journey) })
                        }
                    }
                }
            }
        }
        if (timetable?.nextTime != null && !isOffline) {
            item {
                OutlinedButton(
                    onClick = onLoadLater,
                    enabled = !loadingMore && !isLoading,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text(if (loadingMore) "Loading later departures…" else "Load later departures")
                }
            }
        }
        item {
            Text(
                "Timetables are shown for the selected service date. Saved copies remain available offline.",
                color = SignalMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertsScreen(
    alerts: List<ServiceAlert>,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onBack: () -> Unit,
    error: String? = null,
    savedTripAlertIds: Set<String> = emptySet(),
) {
    val pinnedAlerts = remember(alerts, savedTripAlertIds) {
        if (savedTripAlertIds.isEmpty()) emptyList() else alerts.filter { it.id in savedTripAlertIds }
    }
    val otherAlerts = remember(alerts, savedTripAlertIds) {
        if (savedTripAlertIds.isEmpty()) alerts else alerts.filterNot { it.id in savedTripAlertIds }
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Live disruptions and advisories",
                    color = SignalMuted,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRefresh, enabled = !isLoading) {
                    Text(if (isLoading) "Refreshing…" else "Refresh")
                }
            }
        }
        if (error != null && alerts.isEmpty()) {
            item {
                OfflineStateCard(
                    title = "Alerts unavailable",
                    message = error,
                    onRetry = onRefresh,
                )
            }
        } else if (error != null && alerts.isNotEmpty()) {
            item {
                InlineRetryBanner(
                    message = error,
                    onRetry = onRefresh,
                )
            }
        }
        if (isLoading && alerts.isEmpty()) {
            item { Text("Checking service alerts…", color = SignalMuted) }
        }
        if (!isLoading && alerts.isEmpty() && error == null) {
            item { EmptyNote("You’re all clear", "No active service alerts right now.") }
        }
        if (pinnedAlerts.isNotEmpty()) {
            item {
                Text(
                    "For your saved trips",
                    style = MaterialTheme.typography.labelMedium,
                    color = SignalAmber,
                    fontWeight = FontWeight.Bold,
                )
            }
            itemsIndexed(pinnedAlerts, key = { index, alert -> "pinned:${alert.id}:$index" }) { _, alert ->
                AlertItemCard(alert = alert, highlighted = true)
            }
            if (otherAlerts.isNotEmpty()) {
                item {
                    Text(
                        "All other alerts",
                        style = MaterialTheme.typography.labelMedium,
                        color = SignalMuted,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
        itemsIndexed(otherAlerts, key = { index, alert -> "${alert.id}:$index" }) { _, alert ->
            AlertItemCard(alert = alert, highlighted = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertItemCard(alert: ServiceAlert, highlighted: Boolean) {
    val accent = when {
        alert.severity.contains("major", true) || alert.severity.contains("high", true) || alert.severity.contains("severe", true) -> SignalRed
        alert.severity.contains("minor", true) || alert.severity.contains("warn", true) || alert.severity.contains("delay", true) -> SignalAmber
        else -> Color(0xFF005AA3)
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (highlighted) SignalAmber.copy(alpha = 0.08f) else MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .border(
                width = if (highlighted) 1.5.dp else 1.dp,
                color = if (highlighted) SignalAmber.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(14.dp),
            ),
    ) {
        Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(accent))
            Column(
                Modifier
                    .weight(1f)
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (highlighted) {
                    Tag("Saved trip")
                }
                if (alert.lines.isNotEmpty()) {
                    val isRegional = alert.title.contains("XPT", ignoreCase = true) ||
                        alert.title.contains("XPLORER", ignoreCase = true) ||
                        alert.title.contains("TrainLink", ignoreCase = true) ||
                        alert.title.contains("Regional", ignoreCase = true) ||
                        alert.body.contains("XPT", ignoreCase = true) ||
                        alert.body.contains("XPLORER", ignoreCase = true) ||
                        alert.body.contains("TrainLink", ignoreCase = true)
                    val isRailContext = isRegional ||
                        alert.title.contains("train", ignoreCase = true) ||
                        alert.title.contains("rail", ignoreCase = true)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        alert.lines.take(6).forEach { line ->
                            val trimmedLine = line.trim()
                            val isRegionalNumber = isRegional || trimmedLine in REGIONAL_TRAIN_NUMBERS
                            val lineMode = if (isRailContext || isRegionalNumber) "train" else ""
                            val overrideColors = if (isRegionalNumber) Color(0xFFF6891F) to Color.Black else null
                            ModeBadge(trimmedLine, lineMode, overrideColors = overrideColors)
                        }
                    }
                }
                val cleanTitle = cleanRiderLabel(alert.title, "Service advisory")
                val cleanBody = cleanRiderLabel(alert.body)
                Text(cleanTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = SignalInk)
                if (cleanBody.isNotBlank() && cleanBody != cleanTitle) {
                    Text(cleanBody, style = MaterialTheme.typography.bodySmall, color = SignalMuted)
                }
                alert.updated?.let { raw ->
                    val rel = relativeAlertTime(raw)
                    if (rel != null) {
                        Text("Updated $rel", style = MaterialTheme.typography.labelSmall, color = SignalMuted)
                    }
                }
            }
        }
    }
}

private fun relativeAlertTime(raw: String): String? {
    val instant = runCatching { OffsetDateTime.parse(raw).toInstant() }
        .recoverCatching { Instant.parse(raw) }
        .getOrNull() ?: return raw.take(16).takeIf(String::isNotBlank)
    val mins = ((System.currentTimeMillis() - instant.toEpochMilli()) / 60_000L).coerceAtLeast(0L)
    return when {
        mins < 1L -> "just now"
        mins < 60L -> "${mins}m ago"
        mins < 1_440L -> "${mins / 60L}h ago"
        else -> "${mins / 1_440L}d ago"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: SignalPreferences,
    onPreferencesChange: (SignalPreferences) -> Unit,
    onAbout: () -> Unit,
    onSaved: () -> Unit,
    onReplayOnboarding: () -> Unit = {},
) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Make Next Signal work your way", color = SignalMuted, style = MaterialTheme.typography.bodySmall)
        }
        item {
            SettingGroup("Appearance") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("System", "Light", "Dark").forEach { value ->
                        FilterChip(
                            selected = preferences.theme == value,
                            onClick = { onPreferencesChange(preferences.copy(theme = value)) },
                            label = { Text(value) },
                            colors = signalFilterChipColors(),
                        )
                    }
                }
            }
        }
        item {
            SettingGroup("Time format") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("24-hour", "12-hour").forEach { value ->
                        FilterChip(
                            selected = preferences.timeFormat == value,
                            onClick = { onPreferencesChange(preferences.copy(timeFormat = value)) },
                            label = { Text(value) },
                            colors = signalFilterChipColors(),
                        )
                    }
                }
            }
        }
        item {
            SettingGroup("Service updates") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Journey alerts", fontWeight = FontWeight.Medium)
                        Text("Show service alerts matching your saved trips and routes", color = SignalMuted, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(preferences.notifications, { onPreferencesChange(preferences.copy(notifications = it)) })
                }
            }
        }
        item {
            SettingGroup("Sydney line colours") {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        "T1" to "train", "T2" to "train", "T3" to "train",
                        "T4" to "train", "T5" to "train", "T6" to "train",
                        "T7" to "train", "T8" to "train", "T9" to "train",
                        "M1" to "metro", "BMT" to "train", "CCN" to "train", "SCO" to "train",
                        "HUN" to "train", "SHL" to "train",
                        "L1" to "light_rail", "L2" to "light_rail", "L3" to "light_rail", "L4" to "light_rail",
                        "F1" to "ferry", "F3" to "ferry", "F4" to "ferry",
                        "B1" to "bus", "Bus" to "bus", "N50" to "bus",
                    ).forEach { (code, mode) ->
                        ModeBadge(code, mode)
                    }
                }
            }
        }
        item {
            OutlinedButton(
                onClick = onReplayOnboarding,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("How to use Next Signal")
            }
        }
        item {
            OutlinedButton(
                onClick = onSaved,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("Saved timetables and journeys")
            }
        }
        item {
            OutlinedButton(
                onClick = onAbout,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                Text("About · data · privacy · terms")
            }
        }
        item {
            Text(
                "Next Signal uses Transport for NSW open data. Availability and update frequency depend on the source feed.",
                color = SignalMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            AboutSection(
                "Transport data",
                "Service times, stop details and vehicle locations are provided through Transport for NSW open data. A vehicle marker shows the latest reported position and may be delayed or unavailable.",
            )
        }
        item {
            AboutSection(
                "Privacy",
                "Saved timetables, favourite services and preferences are stored on this device. If you use nearby search, the app sends your location to look up nearby stops.",
            )
        }
        item {
            AboutSection(
                "Terms of use",
                "Use live information as a guide and follow station signs and staff instructions. Next Signal is an independent travel companion and is not an official Transport for NSW app.",
            )
        }
        item { TextButton(onClick = onBack) { Text("Back") } }
    }
}

// -----------------------------------------------------------------------------
// Shared UI primitives
// -----------------------------------------------------------------------------

@Composable
private fun ClearTextButton(onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = "Clear" },
    ) {
        Text("×", fontSize = 20.sp, color = SignalMuted, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun StationInput(
    label: String,
    query: String,
    matches: List<Stop>,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSelect: (Stop) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth().testTag("plan_input_$label"),
            label = { Text(label) },
            trailingIcon = if (query.isNotEmpty()) {
                { ClearTextButton(onClearQuery) }
            } else null,
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
        )
        AnimatedVisibility(query.isNotBlank() && matches.isNotEmpty()) {
            Column(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                matches.take(5).forEachIndexed { idx, stop ->
                    SuggestionRow(
                        stop = stop,
                        rowModifier = Modifier.testTag("plan_suggestion_${label}_$idx"),
                    ) { onSelect(stop) }
                }
            }
        }
    }
}

@Composable
private fun NearbyHighlightCard(
    stop: Stop,
    isActiveStation: Boolean,
    approximate: Boolean = false,
    onClick: () -> Unit,
) {
    val stopMode = stopGlyphMode(stop)
    val modeName = stopMode?.name?.lowercase().orEmpty()
    val (badgeBg, badgeFg) = officialLineColors("", modeName)
    val distanceText = formatDistanceAway(stop.distanceMeters, approximate = approximate)
    val badgeTitle = closestBadgeLabel(stopMode)
    val cleanName = cleanRiderLabel(stop.name, "Nearest station")

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isActiveStation) 1.5.dp else 1.dp,
                color = if (isActiveStation) badgeBg else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp),
            ),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(badgeBg),
                contentAlignment = Alignment.Center,
            ) {
                SignalGlyph(
                    name = modeGlyphName(stopMode),
                    modifier = Modifier.size(22.dp),
                    tint = badgeFg,
                    contentDescription = modeContentDescription(stopMode),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        badgeTitle,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(badgeBg.copy(alpha = 0.14f))
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (badgeBg == Color(0xFFF99D1C) || badgeBg == Color(0xFFF6A800)) Color(0xFF9A5B00) else badgeBg,
                    )
                    if (distanceText != null) {
                        Text(
                            distanceText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = SignalLiveGreen,
                        )
                    }
                }
                Text(
                    cleanName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = SignalInk,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildString {
                        append(friendlyModeLabel("", modeName))
                        if (isActiveStation) append(" · Showing departures")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalMuted,
                )
            }
        }
    }
}

@Composable
private fun SuggestionRow(
    stop: Stop,
    approximate: Boolean = false,
    rowModifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val stopMode = stopGlyphMode(stop)
    val modeName = stopMode?.name?.lowercase().orEmpty()
    val distanceText = formatDistanceAway(stop.distanceMeters, approximate = approximate)
    val subtitle = listOfNotNull(
        friendlyModeLabel("", modeName).takeIf { stopMode != null },
        distanceText,
    ).joinToString(" · ")
    Row(
        rowModifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(9.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            SignalGlyph(
                name = modeGlyphName(stopMode),
                modifier = Modifier.size(18.dp),
                tint = SignalPrimary,
                contentDescription = modeContentDescription(stopMode),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                cleanRiderLabel(stop.name, "Transit stop"),
                fontWeight = FontWeight.Medium,
                color = SignalInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun signalFilterChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = MaterialTheme.colorScheme.primary,
    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
)

@Composable
internal fun ModeBadge(line: String, mode: String, overrideColors: Pair<Color, Color>? = null) {
    val label = extractLineCode(line, mode)
    val (bg, fg) = overrideColors ?: officialLineColors(line, mode)
    Text(
        text = label,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        color = fg,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
    )
}

@Composable
private fun rememberDepartureClock(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

@Composable
private fun StopRow(call: Call, defaultMode: String) {
    val callMode = call.mode?.name?.lowercase() ?: defaultMode
    val stopTitle = cleanRiderLabel(call.stop.name.substringBefore(','), "Transit stop")
    val platform = formatPlatform(call.departurePlatform ?: call.platform ?: call.arrivalPlatform, callMode)
        ?.takeIf { plat ->
            !call.stop.name.contains(plat, ignoreCase = true) && !plat.equals(stopTitle, ignoreCase = true)
        }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dotColor = call.line?.let { officialLineColors(it, callMode).first }
                ?: call.mode?.let { officialLineColors("", callMode).first }
                ?: SignalPrimary
            Box(Modifier.size(9.dp).clip(CircleShape).background(dotColor))
            Spacer(Modifier.width(12.dp))
            Text(
                stopTitle,
                modifier = Modifier.weight(1f),
                fontWeight = if (call.isTransfer) FontWeight.Bold else FontWeight.Normal,
                color = SignalInk,
            )
            if (platform != null) {
                Text(
                    platform,
                    style = MaterialTheme.typography.labelSmall,
                    color = SignalMuted,
                    modifier = Modifier.padding(end = 8.dp),
                )
            }
            Text(
                riderTime(call.time, LocalTwelveHourClock.current, ""),
                color = SignalMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (call.isTransfer && !call.transferToLine.isNullOrBlank()) {
            Row(
                Modifier.padding(start = 21.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("Change to", style = MaterialTheme.typography.labelSmall, color = SignalMuted)
                ModeBadge(call.transferToLine, callMode)
            }
        }
    }
}

@Composable
private fun SavedItem(title: String, subtitle: String, badge: String, onClick: () -> Unit, onRemove: () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = SignalInk)
                Text(subtitle, color = SignalMuted, style = MaterialTheme.typography.bodySmall)
            }
            Tag(badge)
            TextButton(onClick = onRemove) { Text("Remove") }
        }
    }
}

@Composable
private fun QuickRouteCard(title: String, subtitle: String, glyph: String, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, shape = RoundedCornerShape(16.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                SignalGlyph(glyph, Modifier.size(20.dp), MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = SignalInk)
                Text(subtitle, color = SignalMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun Tag(text: String) {
    Text(
        text,
        Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
    )
}

@Composable
private fun EmptyNote(title: String, body: String, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = SignalInk)
            Text(body, color = SignalMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun OfflineStateCard(
    title: String,
    message: String,
    onRetry: () -> Unit,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier
            .fillMaxWidth()
            .border(0.75.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                SignalGlyph("signal", Modifier.size(22.dp), SignalMuted)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = SignalInk,
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = SignalMuted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = RoundedCornerShape(12.dp),
            ) {
                Text("Retry", fontWeight = FontWeight.SemiBold)
            }
            if (secondaryLabel != null && onSecondary != null) {
                OutlinedButton(
                    onClick = onSecondary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text(secondaryLabel)
                }
            }
        }
    }
}

@Composable
private fun InlineRetryBanner(
    message: String,
    onRetry: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(SignalAmber.copy(alpha = 0.14f))
            .border(0.75.dp, SignalAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = SignalInk,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TextButton(
            onClick = onRetry,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text(
                "Retry",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = SignalAmber,
            )
        }
    }
}

@Composable
private fun ErrorNote(text: String) {
    Text(
        text,
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.errorContainer)
            .border(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(13.dp),
        color = MaterialTheme.colorScheme.onErrorContainer,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Medium,
    )
}

@Composable
private fun SettingGroup(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = SignalInk)
            content()
        }
    }
}

@Composable
private fun AboutSection(title: String, body: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp)),
    ) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, color = SignalInk)
            Text(body, color = SignalMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
