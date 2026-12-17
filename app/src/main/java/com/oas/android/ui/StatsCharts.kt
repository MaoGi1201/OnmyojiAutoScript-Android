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

/** Earliest start → latest end across the day, used for the hero caption. */
internal fun activeSpan(day: StatsDayData?): String {
    val runs = day?.tasks?.flatMap { it.runs }.orEmpty()
    if(runs.isEmpty()) return "有效运行时段"
    val start = runs.mapNotNull { parseRunClock(it.startTime) }.minOrNull() ?: return "有效运行时段"
    val end = runs.mapNotNull { parseRunClock(it.endTime) }.maxOrNull() ?: return "有效运行时段"
    val spanSeconds = max(0.0, java.time.Duration.between(start, end).seconds.toDouble())
    return "${formatClockMinutes(start.toString().replace('T', ' '))} → " +
        "${formatClockMinutes(end.toString().replace('T', ' '))} · ${formatStatsDuration(spanSeconds)}"
}

/** `今天 16:41 → 18:45 · 2h 4m 6s` under the today track. */
internal fun trackCaption(day: StatsDayData?): String {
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
internal fun StatsHero(totalSeconds: Double, effective: Int, span: String) {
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
internal fun StatsSummaryStrip(taskCount: Int, runCount: Int, battleCount: Int, avgRunSeconds: Double) {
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
internal fun StatsHourTracks(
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
internal fun HourTrackRow(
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
internal fun HourFilterBadge(hour: Int, onClear: () -> Unit) {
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
internal fun StatsMetricRow(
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

internal val labelColumnWidth = 90.dp

@Composable
internal fun StatsAxisHeader(ticks: List<Double>, metric: StatsMetric) {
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
internal fun StatsBarRow(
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
internal fun StatsDetailSection(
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
