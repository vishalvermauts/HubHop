package com.nextsignal.transit

import androidx.compose.runtime.staticCompositionLocalOf
import java.time.LocalTime
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val LocalTwelveHourClock = staticCompositionLocalOf { false }
private val sydneyZone = ZoneId.of("Australia/Sydney")
private val shortClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val twelveHourClock = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)

internal fun riderTime(value: String?, twelveHour: Boolean = false, missing: String = "—"): String {
    if (value.isNullOrBlank()) return missing
    val time = runCatching { OffsetDateTime.parse(value).atZoneSameInstant(sydneyZone).toLocalTime() }
        .recoverCatching { LocalTime.parse(value) }
        .getOrNull() ?: return missing
    return time.format(if (twelveHour) twelveHourClock else shortClock)
}

internal fun departureEpoch(value: String?): Long? = value?.let {
    runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
}

internal fun departureCountdown(value: String?, now: Long = Instant.now().toEpochMilli()): String? {
    val event = departureEpoch(value) ?: return null
    val remaining = event - now
    if (remaining < -60_000) return "Departed"
    if (remaining < 60_000) return "Due now"
    val minutes = (remaining + 59_999) / 60_000
    return if (minutes < 120) "Departs in $minutes min"
    else if (minutes < 1_440) "Departs in ${minutes / 60} h ${minutes % 60} min"
    else null
}
