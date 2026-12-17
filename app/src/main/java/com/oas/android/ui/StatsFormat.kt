// OASX 0.3.25 statistics_panel.dart / statistics_hour_track.dart / statistics_history_chart.dart
// / statistics_detail_section.dart ported to Compose.
package com.oas.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** OASX `ScriptStatisticsChartMetric`: five chart measures, in upstream order. */
internal enum class StatsMetric(val label: String, val usesDuration: Boolean) {
    DURATION("总时长", true),
    RUN_COUNT("次数", false),
    BATTLE_COUNT("战斗", false),
    BATTLE_AVG("战均", true),
    AVG_RUN("均时", true)
}

internal enum class StatsSortField(val label: String) {
    DATA("数据"),
    TIME("时间")
}

/** OASX `AppColors.chartPalette`, in the same order. */
internal val statsPalette = listOf(
    Color(0xFF2563EB),
    Color(0xFFDC2626),
    Color(0xFF16A34A),
    Color(0xFFD97706),
    Color(0xFF7C3AED),
    Color(0xFF0891B2)
)

internal fun statsTaskColor(name: String): Color = statsPalette[abs(name.hashCode()) % statsPalette.size]

internal fun formatStatsDuration(seconds: Double): String {
    val total = max(0, seconds.roundToInt())
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return when {
        h > 0 -> "${h}h ${m}m ${s}s"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

internal fun formatStatsAxisTick(value: Double, metric: StatsMetric): String = when {
    metric.usesDuration -> {
        val total = max(0, value.roundToInt())
        when {
            total == 0 -> "0"
            total >= 3600 -> "${total / 3600}h"
            total >= 60 -> "${total / 60}m"
            else -> "${total}s"
        }
    }
    else -> value.roundToInt().toString()
}

/** `2026-11-25 04:51:56.941` -> `04:51:56`; already-short values pass through. */
internal fun formatClockPart(raw: String): String {
    val trimmed = raw.trim()
    val idx = trimmed.indexOf(' ')
    val clock = if(idx >= 0) trimmed.substring(idx + 1) else trimmed
    val dot = clock.indexOf('.')
    return if(dot > 0) clock.substring(0, dot) else clock
}

internal fun formatClockMinutes(raw: String): String {
    val full = formatClockPart(raw)
    return if(full.length >= 5) full.substring(0, 5) else full
}

internal fun parseRunClock(raw: String): LocalDateTime? = try {
    if(raw.isBlank()) null else LocalDateTime.parse(raw.trim().replace(' ', 'T'))
} catch(_: Exception) { null }

internal fun StatsTaskSummary.metricValue(metric: StatsMetric): Double = when(metric) {
    StatsMetric.DURATION -> totalDurationSeconds
    StatsMetric.RUN_COUNT -> runCount.toDouble()
    StatsMetric.BATTLE_COUNT -> battleCount.toDouble()
    StatsMetric.BATTLE_AVG -> battleAvgDurationSeconds
    StatsMetric.AVG_RUN -> if(runCount <= 0) 0.0 else totalDurationSeconds / runCount
}

internal fun formatMetricValue(value: Double, metric: StatsMetric): String = when(metric) {
    StatsMetric.DURATION, StatsMetric.BATTLE_AVG, StatsMetric.AVG_RUN -> formatStatsDuration(value)
    StatsMetric.RUN_COUNT, StatsMetric.BATTLE_COUNT -> "${value.roundToInt()}"
}

internal fun resolveStatsInterval(maxValue: Double, metric: StatsMetric): Double = if(metric.usesDuration) {
    when {
        maxValue <= 600.0 -> 120.0
        maxValue <= 3600.0 -> 600.0
        maxValue <= 4 * 3600.0 -> 1800.0
        else -> 3600.0
    }
} else {
    when {
        maxValue <= 10.0 -> 2.0
        maxValue <= 50.0 -> 10.0
        maxValue <= 100.0 -> 20.0
        else -> max(ceil(maxValue / 5.0), 1.0)
    }
}

/**
 * Seconds of [run] that fall inside [hour] of its own start date.
 *
 * OASX `statisticsRunSecondsInHour`: a run crossing an hour boundary contributes
 * only its share to each bucket, so the heat track matches the day total.
 */
internal fun runSecondsInHour(run: StatsTaskRun, hour: Int): Double {
    val start = parseRunClock(run.startTime) ?: return 0.0
    val end = parseRunClock(run.endTime) ?: return 0.0
    val hourStart = start.toLocalDate().atTime(hour, 0)
    val hourEnd = hourStart.plusHours(1)
    val from = if(start.isAfter(hourStart)) start else hourStart
    val to = if(end.isBefore(hourEnd)) end else hourEnd
    val seconds = java.time.Duration.between(from, to).seconds.toDouble()
    return if(seconds > 0) seconds else 0.0
}

/** 24 buckets of run seconds for one day, split by hour overlap. */
internal fun hourlyBuckets(day: StatsDayData?): DoubleArray {
    val buckets = DoubleArray(24)
    day?.tasks?.forEach { summary ->
        summary.runs.forEach { run ->
            for(hour in 0..23) {
                val seconds = runSecondsInHour(run, hour)
                if(seconds > 0) buckets[hour] += seconds
            }
        }
    }
    return buckets
}

/**
 * Recomputes one task row from the runs overlapping [hour], returning null when
 * none do. OASX `_restrictEntryToHour` keeps the bars and the heat track telling
 * the same story once an hour filter is on.
 */
internal fun StatsTaskSummary.restrictToHour(hour: Int): StatsTaskSummary? {
    val inHour = runs.filter { runSecondsInHour(it, hour) > 0.0 }
    if(inHour.isEmpty()) return null
    val seconds = inHour.sumOf { runSecondsInHour(it, hour) }
    val battles = inHour.sumOf { it.battleCount }
    val battleSeconds = inHour.sumOf { it.battleCount * it.battleAvgDurationSeconds }
    return copy(
        runCount = inHour.size,
        totalDurationSeconds = seconds,
        battleCount = battles,
        battleAvgDurationSeconds = if(battles > 0) battleSeconds / battles else 0.0,
        runs = inHour
    )
}
