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
private enum class StatsMetric(val label: String, val usesDuration: Boolean) {
    DURATION("总时长", true),
    RUN_COUNT("次数", false),
    BATTLE_COUNT("战斗", false),
    BATTLE_AVG("战均", true),
    AVG_RUN("均时", true)
}

private enum class StatsSortField(val label: String) {
    DATA("数据"),
    TIME("时间")
}

/** OASX `AppColors.chartPalette`, in the same order. */
private val statsPalette = listOf(
    Color(0xFF2563EB),
    Color(0xFFDC2626),
    Color(0xFF16A34A),
    Color(0xFFD97706),
    Color(0xFF7C3AED),
    Color(0xFF0891B2)
)

private fun statsTaskColor(name: String): Color = statsPalette[abs(name.hashCode()) % statsPalette.size]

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

private fun formatStatsAxisTick(value: Double, metric: StatsMetric): String = when {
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
private fun formatClockPart(raw: String): String {
    val trimmed = raw.trim()
    val idx = trimmed.indexOf(' ')
    val clock = if(idx >= 0) trimmed.substring(idx + 1) else trimmed
    val dot = clock.indexOf('.')
    return if(dot > 0) clock.substring(0, dot) else clock
}

private fun formatClockMinutes(raw: String): String {
    val full = formatClockPart(raw)
    return if(full.length >= 5) full.substring(0, 5) else full
}

private fun parseRunClock(raw: String): LocalDateTime? = try {
    if(raw.isBlank()) null else LocalDateTime.parse(raw.trim().replace(' ', 'T'))
} catch(_: Exception) { null }

private fun StatsTaskSummary.metricValue(metric: StatsMetric): Double = when(metric) {
    StatsMetric.DURATION -> totalDurationSeconds
    StatsMetric.RUN_COUNT -> runCount.toDouble()
    StatsMetric.BATTLE_COUNT -> battleCount.toDouble()
    StatsMetric.BATTLE_AVG -> battleAvgDurationSeconds
    StatsMetric.AVG_RUN -> if(runCount <= 0) 0.0 else totalDurationSeconds / runCount
}

private fun formatMetricValue(value: Double, metric: StatsMetric): String = when(metric) {
    StatsMetric.DURATION, StatsMetric.BATTLE_AVG, StatsMetric.AVG_RUN -> formatStatsDuration(value)
    StatsMetric.RUN_COUNT, StatsMetric.BATTLE_COUNT -> "${value.roundToInt()}"
}

private fun resolveStatsInterval(maxValue: Double, metric: StatsMetric): Double = if(metric.usesDuration) {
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
private fun runSecondsInHour(run: StatsTaskRun, hour: Int): Double {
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
private fun hourlyBuckets(day: StatsDayData?): DoubleArray {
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
private fun StatsTaskSummary.restrictToHour(hour: Int): StatsTaskSummary? {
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

@Composable
fun StatisticsPanel(controller: OasController) {
    var metric by remember { mutableStateOf(StatsMetric.DURATION) }
    var sortField by remember { mutableStateOf(StatsSortField.DATA) }
    var descending by remember { mutableStateOf(true) }
    var sortMenu by remember { mutableStateOf(false) }
    var focusedTask by remember { mutableStateOf("") }
    var tasksExpanded by remember { mutableStateOf(false) }
    var runsExpanded by remember { mutableStateOf(false) }
    var selectedHour by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(controller.activePreset) {
        focusedTask = ""
        controller.loadStats()
    }
    // Today follows the Binder form of GET /stats/{script}/stream; stop it when leaving the page.
    DisposableEffect(Unit) {
        onDispose { controller.stopStatisticsStream() }
    }

    val day = controller.statsDay
    val compareDay = controller.statsCompareDay

    // Stats come from log banners, where the task title is upper-cased
    // (REALMRAID / AREABOSS), while the label table is keyed by camel case
    // (RealmRaid / AreaBoss). Match case-insensitively so stats are localized too.
    fun labelOf(name: String): String {
        val labels = controller.labels
        labels.optString(name).takeIf { it.isNotBlank() }?.let { return it }
        val wanted = name.replace(" ", "").lowercase()
        val keys = labels.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.replace(" ", "").lowercase() == wanted) {
                labels.optString(key).takeIf { it.isNotBlank() }?.let { return it }
            }
        }
        return name
    }

    val sortedTasks = remember(day, metric, sortField, descending, selectedHour) {
        val raw = day?.tasks.orEmpty()
            .filter { it.metricValue(metric) > 0 || (metric == StatsMetric.DURATION && it.totalDurationSeconds > 0) }
        val scoped = selectedHour?.let { hour -> raw.mapNotNull { it.restrictToHour(hour) } } ?: raw
        val sorted = when(sortField) {
            StatsSortField.DATA -> scoped.sortedBy { it.metricValue(metric) }
            StatsSortField.TIME -> scoped.sortedBy { it.runs.lastOrNull()?.endTime ?: "" }
        }
        if(descending) sorted.reversed() else sorted
    }

    LaunchedEffect(sortedTasks) {
        if(sortedTasks.isNotEmpty() && sortedTasks.none { it.taskName == focusedTask }) {
            focusedTask = sortedTasks.first().taskName
            runsExpanded = false
        }
    }

    val focusedSummary = sortedTasks.firstOrNull { it.taskName == focusedTask }
    val focusedRuns = remember(focusedSummary) { focusedSummary?.runs.orEmpty().reversed() }
    val todayBuckets = remember(day) { hourlyBuckets(day) }
    val compareBuckets = remember(compareDay) { hourlyBuckets(compareDay) }

    val totalSeconds = day?.totalRuntimeSeconds ?: 0.0
    val taskSeconds = day?.tasks?.sumOf { it.totalDurationSeconds } ?: 0.0
    val effective = if(totalSeconds > 0.0) (taskSeconds / totalSeconds * 100).roundToInt() else 0
    val runCount = day?.totalTaskRunCount ?: 0
    val avgRunSeconds = if(runCount <= 0) 0.0 else taskSeconds / runCount

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 16.dp)
    ) {
        item {
            StatsDateRow(
                dates = controller.statsDates,
                selected = controller.statsSelectedDate,
                isToday = controller.statsSelectedDate == LocalDate.now().toString(),
                live = controller.statsLive,
                onSelect = { controller.loadStats(it) }
            )
            Spacer(Modifier.height(10.dp))
        }

        item {
            StatsHero(
                totalSeconds = totalSeconds,
                effective = effective,
                span = remember(day) { activeSpan(day) }
            )
            Spacer(Modifier.height(12.dp))
            StatsSummaryStrip(
                taskCount = day?.tasks?.size ?: 0,
                runCount = runCount,
                battleCount = day?.totalBattleCount ?: 0,
                avgRunSeconds = avgRunSeconds
            )
            Spacer(Modifier.height(12.dp))
            StatsHourTracks(
                today = todayBuckets,
                compare = compareBuckets,
                todayCaption = remember(day) { trackCaption(day) },
                compareCaption = remember(compareDay) { trackCaption(compareDay) },
                showCompare = compareDay != null,
                selectedHour = selectedHour,
                onSelectHour = { hour -> selectedHour = if(selectedHour == hour) null else hour },
                onClearHour = { selectedHour = null }
            )
            Spacer(Modifier.height(12.dp))
        }

        item {
            StatsMetricRow(
                metric = metric,
                onMetric = { metric = it },
                sortField = sortField,
                descending = descending,
                sortMenuOpen = sortMenu,
                onSortMenu = { sortMenu = it },
                onSortField = { sortField = it },
                onToggleDirection = { descending = !descending }
            )
            Spacer(Modifier.height(8.dp))
        }

        if(controller.statsError.isNotBlank()) {
            item {
                Text(controller.statsError, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
            }
        }

        if(sortedTasks.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            controller.statsLoading -> "正在统计日志…"
                            selectedHour != null -> "该时段没有运行记录"
                            else -> "当日暂无运行统计数据"
                        },
                        fontSize = 11.5.sp,
                        color = oasxText3()
                    )
                }
            }
        } else {
            val maxVal = sortedTasks.maxOf { it.metricValue(metric) }
            val interval = resolveStatsInterval(maxVal, metric)
            val axisMax = max(interval, ceil(maxVal / interval) * interval)
            val ticks = buildList {
                var cur = 0.0
                while(cur <= axisMax + 0.001 && size < 8) {
                    add(cur)
                    cur += interval
                }
            }
            val visibleTasks = if(tasksExpanded) sortedTasks else sortedTasks.take(9)
            val hiddenTasks = sortedTasks.size - visibleTasks.size

            item {
                StatsAxisHeader(ticks = ticks, metric = metric)
                visibleTasks.forEach { summary ->
                    StatsBarRow(
                        name = labelOf(summary.taskName),
                        value = summary.metricValue(metric),
                        axisMax = axisMax,
                        metric = metric,
                        color = statsTaskColor(summary.taskName),
                        focused = summary.taskName == focusedTask,
                        onClick = {
                            focusedTask = summary.taskName
                            runsExpanded = false
                        }
                    )
                }
                if(hiddenTasks > 0) {
                    Text(
                        "展开剩余 $hiddenTasks 个任务",
                        fontSize = 10.5.sp,
                        color = oasxTeal(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .clickable { tasksExpanded = true }
                            .padding(horizontal = 4.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                    )
                } else if(tasksExpanded && sortedTasks.size > 9) {
                    Text(
                        "收起",
                        fontSize = 10.5.sp,
                        color = oasxTeal(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(26.dp)
                            .clickable { tasksExpanded = false }
                            .padding(horizontal = 4.dp)
                            .wrapContentHeight(Alignment.CenterVertically)
                    )
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = oasxBorder())
                Spacer(Modifier.height(10.dp))
            }

            item {
                if(focusedSummary == null) {
                    Text("点击上方任务查看单次明细", fontSize = 11.sp, color = oasxText3())
                } else {
                    StatsDetailSection(
                        taskName = labelOf(focusedSummary.taskName),
                        color = statsTaskColor(focusedSummary.taskName),
                        runs = focusedRuns,
                        expanded = runsExpanded,
                        onToggle = { runsExpanded = !runsExpanded }
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Header: date chips + live dot
// ---------------------------------------------------------------------------

/** `2026-11-25` -> `今天` / `昨天` / `11-23`. */
private fun statsDayLabel(date: String, today: LocalDate): String = when(date) {
    today.toString() -> "今天"
    today.minusDays(1).toString() -> "昨天"
    else -> {
        val parts = date.split('-')
        if(parts.size == 3) "${parts[1]}-${parts[2]}" else date
    }
}

@Composable
private fun StatsDateRow(
    dates: List<String>,
    selected: String,
    isToday: Boolean,
    live: Boolean,
    onSelect: (String) -> Unit
) {
    val today = LocalDate.now()
    val ordered = (listOf(today.toString(), today.minusDays(1).toString()) + dates)
        .distinct()
        .filter { it.isNotBlank() }
    val head = ordered.take(2)
    val tail = ordered.drop(2)
    var moreOpen by remember { mutableStateOf(false) }
    val selectedInTail = selected in tail

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        head.forEach { date ->
            StatsPillChip(
                label = statsDayLabel(date, today),
                selected = date == selected,
                onClick = { onSelect(date) }
            )
            Spacer(Modifier.width(6.dp))
        }
        if(tail.isNotEmpty()) {
            Box {
                StatsPillChip(
                    label = if(selectedInTail) statsDayLabel(selected, today) else "更多",
                    selected = selectedInTail,
                    caret = true,
                    onClick = { moreOpen = true }
                )
                DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                    tail.forEach { date ->
                        DropdownMenuItem(
                            text = { Text(statsDayLabel(date, today), fontSize = 12.sp) },
                            onClick = { moreOpen = false; onSelect(date) }
                        )
                    }
                }
            }
        }
        Spacer(Modifier.weight(1f))
        if(isToday) {
            val dotColor = if(live) oasxTeal() else oasxText3()
            Box(Modifier.size(6.dp).clip(RoundedCornerShape(999.dp)).background(dotColor))
            Spacer(Modifier.width(5.dp))
            Text(if(live) "实时" else "离线", fontSize = 10.sp, color = oasxText3(), maxLines = 1)
        }
    }
}

/** OASX `_SegmentChip` / `_FilterChip`: 26dp pill, teal when selected. */
@Composable
private fun StatsPillChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    caret: Boolean = false
) {
    val teal = oasxTeal()
    Surface(
        onClick = onClick,
        modifier = Modifier.height(OasDesignTokens.Size.chip),
        shape = RoundedCornerShape(999.dp),
        color = if(selected) oasxTealDim() else Color.Transparent,
        border = BorderStroke(1.dp, if(selected) teal.copy(alpha = 0.45f) else oasxBorder())
    ) {
        Row(
            Modifier.padding(start = if(caret) 9.dp else 10.dp, end = if(caret) 3.dp else 10.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                fontSize = if(caret) 10.5.sp else 11.5.sp,
                fontWeight = if(selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if(selected) teal else oasxText2(),
                maxLines = 1
            )
            if(caret) {
                Icon(Icons.Default.ArrowDropDown, null, Modifier.size(15.dp), tint = if(selected) teal else oasxText3())
            }
        }
    }
}

/** Earliest start → latest end across the day, used for the hero caption. */
private fun activeSpan(day: StatsDayData?): String {
    val runs = day?.tasks?.flatMap { it.runs }.orEmpty()
    if(runs.isEmpty()) return "有效运行时段"
    val start = runs.mapNotNull { parseRunClock(it.startTime) }.minOrNull() ?: return "有效运行时段"
    val end = runs.mapNotNull { parseRunClock(it.endTime) }.maxOrNull() ?: return "有效运行时段"
    val spanSeconds = max(0.0, java.time.Duration.between(start, end).seconds.toDouble())
    return "${formatClockMinutes(start.toString().replace('T', ' '))} → " +
        "${formatClockMinutes(end.toString().replace('T', ' '))} · ${formatStatsDuration(spanSeconds)}"
}

/** `今天 16:41 → 18:45 · 2h 4m 6s` under the today track. */
private fun trackCaption(day: StatsDayData?): String {
    if(day == null) return "无记录"
    val runs = day.tasks.flatMap { it.runs }
    if(runs.isEmpty()) return formatStatsDuration(day.totalRuntimeSeconds.let { if(it > 0) it else 0.0 })
    val start = runs.mapNotNull { parseRunClock(it.startTime) }.minOrNull()
    val end = runs.mapNotNull { parseRunClock(it.endTime) }.maxOrNull()
    val span = if(start != null && end != null) {
        "${formatClockMinutes(start.toString().replace('T', ' '))} → ${formatClockMinutes(end.toString().replace('T', ' '))}"
    } else {
        ""
    }
    return listOf(span, formatStatsDuration(day.totalRuntimeSeconds)).filter { it.isNotBlank() }.joinToString(" · ")
}

// ---------------------------------------------------------------------------
// Hero + summary
// ---------------------------------------------------------------------------

@Composable
private fun StatsHero(totalSeconds: Double, effective: Int, span: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(
                formatStatsDuration(totalSeconds),
                fontSize = 22.sp,
                lineHeight = 24.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.3).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Text(span, fontSize = 10.5.sp, color = oasxText3(), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text("$effective%", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = oasxTeal())
            Text("有效运行占比", fontSize = 9.5.sp, color = oasxText3())
        }
    }
}

/** OASX `_SummaryStrip`: four cells split by 1×20 hairlines. */
@Composable
private fun StatsSummaryStrip(taskCount: Int, runCount: Int, battleCount: Int, avgRunSeconds: Double) {
    val items = listOf(
        "$taskCount" to "任务数",
        "$runCount" to "运行次数",
        "$battleCount" to "战",
        formatStatsDuration(avgRunSeconds) to "均时"
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { index, (value, label) ->
            if(index > 0) {
                Box(Modifier.padding(horizontal = 8.dp).width(1.dp).height(20.dp).background(oasxBorder()))
            }
            Column(Modifier.weight(1f)) {
                Text(value, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, fontSize = 9.5.sp, color = oasxText3(), maxLines = 1)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 24-hour heat tracks (today + optional comparison day)
// ---------------------------------------------------------------------------

@Composable
private fun StatsHourTracks(
    today: DoubleArray,
    compare: DoubleArray,
    todayCaption: String,
    compareCaption: String,
    showCompare: Boolean,
    selectedHour: Int?,
    onSelectHour: (Int) -> Unit,
    onClearHour: () -> Unit
) {
    val peak = max(today.maxOrNull() ?: 0.0, if(showCompare) compare.maxOrNull() ?: 0.0 else 0.0)
    Column(Modifier.fillMaxWidth()) {
        HourTrackRow(
            label = "今天",
            caption = todayCaption,
            buckets = today,
            peak = peak,
            height = 30,
            color = oasxTeal(),
            selectedHour = selectedHour,
            dimmed = false,
            onSelectHour = onSelectHour,
            onClearFilter = onClearHour
        )
        if(showCompare) {
            Spacer(Modifier.height(6.dp))
            HourTrackRow(
                label = "昨天",
                caption = compareCaption,
                buckets = compare,
                peak = peak,
                height = 18,
                color = oasxText3().copy(alpha = 0.7f),
                selectedHour = null,
                dimmed = true,
                onSelectHour = null,
                onClearFilter = null
            )
        }
        Spacer(Modifier.height(3.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00", "06", "12", "18", "24").forEach {
                Text(it, fontSize = 9.sp, color = oasxText3())
            }
        }
    }
}

@Composable
private fun HourTrackRow(
    label: String,
    caption: String,
    buckets: DoubleArray,
    peak: Double,
    height: Int,
    color: Color,
    selectedHour: Int?,
    dimmed: Boolean,
    onSelectHour: ((Int) -> Unit)?,
    onClearFilter: (() -> Unit)? = null
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if(dimmed) oasxText3() else oasxText2()
            )
            Spacer(Modifier.width(6.dp))
            Text(
                caption,
                fontSize = 9.5.sp,
                color = oasxText3(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(6.dp))
            // OASX keeps the badge slot occupied even without a filter so the
            // caption width never jumps the moment an hour is picked.
            Box(Modifier.alpha(if(selectedHour != null && onClearFilter != null) 1f else 0f)) {
                HourFilterBadge(hour = selectedHour ?: 0, onClear = onClearFilter ?: {})
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(Modifier.fillMaxWidth().height(height.dp)) {
            buckets.forEachIndexed { hour, seconds ->
                val hasRun = seconds > 0.0
                val ratio = if(peak <= 0.0) 0.0 else (seconds / peak).coerceIn(0.0, 1.0)
                val fillHeight = if(hasRun) max(2.0, ratio * height) else 0.0
                Box(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 0.5.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(3.dp))
                        .background(oasxSurface3())
                        .then(
                            if(onSelectHour != null && hasRun) Modifier.clickable { onSelectHour(hour) } else Modifier
                        )
                ) {
                    if(selectedHour == hour) {
                        Box(Modifier.fillMaxSize().background(color.copy(alpha = 0.26f)))
                    }
                    if(hasRun) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(fillHeight.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(color.copy(alpha = if(dimmed) 0.55f else 0.92f))
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Metric chips + sort control
// ---------------------------------------------------------------------------

/** OASX `_HourFilterBadge`: 20dp pill showing `HH:00–HH:00` plus a clear glyph. */
@Composable
private fun HourFilterBadge(hour: Int, onClear: () -> Unit) {
    val teal = oasxTeal()
    Surface(
        onClick = onClear,
        modifier = Modifier.height(20.dp),
        shape = RoundedCornerShape(999.dp),
        color = oasxTealDim(),
        border = BorderStroke(1.dp, teal.copy(alpha = 0.45f))
    ) {
        Row(
            Modifier.padding(start = 8.dp, end = 4.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "%02d:00–%02d:00".format(hour, hour + 1),
                fontSize = 9.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = teal,
                maxLines = 1
            )
            Icon(Icons.Default.Close, null, Modifier.size(12.dp), tint = teal)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatsMetricRow(
    metric: StatsMetric,
    onMetric: (StatsMetric) -> Unit,
    sortField: StatsSortField,
    descending: Boolean,
    sortMenuOpen: Boolean,
    onSortMenu: (Boolean) -> Unit,
    onSortField: (StatsSortField) -> Unit,
    onToggleDirection: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatsMetric.entries.forEach { option ->
                StatsPillChip(
                    label = option.label,
                    selected = metric == option,
                    onClick = { onMetric(option) }
                )
            }
        }
        Spacer(Modifier.width(6.dp))
        Box {
            StatsPillChip(
                label = sortField.label,
                selected = false,
                caret = true,
                onClick = { onSortMenu(true) }
            )
            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { onSortMenu(false) }) {
                StatsSortField.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label, fontSize = 12.sp) },
                        onClick = { onSortMenu(false); onSortField(option) }
                    )
                }
            }
        }
        Box(
            Modifier.size(26.dp).clip(RoundedCornerShape(999.dp)).clickable(onClick = onToggleDirection),
            contentAlignment = Alignment.Center
        ) {
            Text(if(descending) "↓" else "↑", fontSize = 13.sp, color = oasxText2())
        }
    }
}

// ---------------------------------------------------------------------------
// Chart: axis header + pill bars
// ---------------------------------------------------------------------------

private val labelColumnWidth = 90.dp

@Composable
private fun StatsAxisHeader(ticks: List<Double>, metric: StatsMetric) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(18.dp), verticalAlignment = Alignment.Bottom) {
            Spacer(Modifier.width(labelColumnWidth))
            Spacer(Modifier.width(8.dp))
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceBetween) {
                ticks.forEach { tick ->
                    Text(
                        formatStatsAxisTick(tick, metric),
                        fontSize = 9.sp,
                        color = oasxText3(),
                        maxLines = 1
                    )
                }
            }
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(labelColumnWidth))
            Spacer(Modifier.width(8.dp))
            HorizontalDivider(Modifier.weight(1f), thickness = 1.dp, color = oasxBorder().copy(alpha = 0.7f))
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun StatsBarRow(
    name: String,
    value: Double,
    axisMax: Double,
    metric: StatsMetric,
    color: Color,
    focused: Boolean,
    onClick: () -> Unit
) {
    val ratio = if(axisMax <= 0.0) 0.0 else value / axisMax
    Row(
        Modifier
            .fillMaxWidth()
            .height(34.dp)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(3.dp), contentAlignment = Alignment.Center) {
            if(focused) {
                Box(Modifier.width(2.dp).height(16.dp).background(color, RoundedCornerShape(999.dp)))
            }
        }
        Spacer(Modifier.width(5.dp))
        Text(
            name,
            fontSize = 10.5.sp,
            lineHeight = 12.sp,
            color = if(focused) color else oasxText2(),
            fontWeight = if(focused) FontWeight.Bold else FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(labelColumnWidth)
        )
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(14.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(oasxSurface3().copy(alpha = 0.5f))
            )
            if(ratio > 0.0) {
                // 0-value tasks draw nothing: an 8dp stub reads as "some data" and misleads.
                val barFraction = max(ratio, 0.02).toFloat().coerceAtMost(1f)
                Box(
                    Modifier
                        .fillMaxWidth(barFraction)
                        .height(if(focused) 20.dp else 16.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(color.copy(alpha = if(focused) 0.92f else 0.76f))
                )
            }
            Box(Modifier.align(Alignment.CenterEnd)) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if(ratio > 0.75) oasxSurface3() else Color.Transparent,
                    border = BorderStroke(0.8.dp, color.copy(alpha = 0.5f))
                ) {
                    Text(
                        formatMetricValue(value, metric),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = oasxText2(),
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Detail: focused task runs
// ---------------------------------------------------------------------------

@Composable
private fun StatsDetailSection(
    taskName: String,
    color: Color,
    runs: List<StatsTaskRun>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val battleCount = runs.sumOf { it.battleCount }
    val durationSeconds = runs.sumOf { it.durationSeconds }
    val avgSeconds = if(runs.isEmpty()) 0.0 else durationSeconds / runs.size
    val summary = if(battleCount > 0) {
        "$battleCount 战  ·  均时 ${formatStatsDuration(avgSeconds)}"
    } else {
        formatStatsDuration(avgSeconds)
    }
    val visible = if(expanded) runs else runs.take(4)
    val hidden = runs.size - visible.size

    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(3.dp).height(12.dp).background(color, RoundedCornerShape(999.dp)))
            Spacer(Modifier.width(7.dp))
            Text(
                "$taskName · ${runs.size} 次运行",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Text(summary, fontSize = 10.sp, color = oasxText3(), maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        if(runs.isEmpty()) {
            Text("暂无单次明细记录", fontSize = 10.5.sp, color = oasxText3())
            return@Column
        }
        // Column header: # / 时段 / 耗时 / 战
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp)) {
            Text("#", fontSize = 9.sp, color = oasxText3(), modifier = Modifier.width(22.dp))
            Text("时段", fontSize = 9.sp, color = oasxText3(), modifier = Modifier.weight(1f))
            Text("耗时", fontSize = 9.sp, color = oasxText3(), modifier = Modifier.width(54.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            Text("战", fontSize = 9.sp, color = oasxText3(), modifier = Modifier.width(32.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
        visible.forEachIndexed { index, run ->
            val serial = runs.size - index
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(26.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("$serial", fontSize = 10.sp, color = oasxText3(), modifier = Modifier.width(22.dp))
                Text(
                    "${formatClockMinutes(run.startTime)} → ${formatClockMinutes(run.endTime)}",
                    fontSize = 10.5.sp,
                    color = oasxText2(),
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    formatStatsDuration(run.durationSeconds),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.width(54.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End
                )
                Text(
                    if(run.battleCount > 0) "${run.battleCount}" else "-",
                    fontSize = 10.5.sp,
                    color = oasxText2(),
                    modifier = Modifier.width(32.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.End
                )
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(oasxBorder().copy(alpha = 0.55f)))
        }
        if(hidden > 0) {
            Text(
                "展开剩余 $hidden 次运行",
                fontSize = 10.5.sp,
                color = oasxTeal(),
                modifier = Modifier.fillMaxWidth().height(26.dp).clickable(onClick = onToggle).wrapContentHeight(Alignment.CenterVertically)
            )
        } else if(expanded && runs.size > 4) {
            Text(
                "收起",
                fontSize = 10.5.sp,
                color = oasxTeal(),
                modifier = Modifier.fillMaxWidth().height(26.dp).clickable(onClick = onToggle).wrapContentHeight(Alignment.CenterVertically)
            )
        }
    }
}
