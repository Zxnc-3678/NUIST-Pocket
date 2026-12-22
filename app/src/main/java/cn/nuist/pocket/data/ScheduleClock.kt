package cn.nuist.pocket.data

import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime

internal fun nextScheduleTickMillis(now: LocalDateTime, sortedBoundaries: List<LocalTime>): Long {
    val minute = now.withSecond(0).withNano(0).plusMinutes(1)
    val event = sortedBoundaries.firstOrNull { it > now.toLocalTime() }?.let { now.toLocalDate().atTime(it) }
    val next = if (event != null && event < minute) event else minute
    return (Duration.between(now, next).toNanos() + 999_999L) / 1_000_000L
}
