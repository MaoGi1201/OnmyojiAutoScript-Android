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
internal fun StatsPillChip(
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
