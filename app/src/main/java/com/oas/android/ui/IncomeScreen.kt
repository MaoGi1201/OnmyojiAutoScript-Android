// Port of OASX income_panel.dart + income_trend_section.dart (assets tab, /income/* contract).
package com.oas.android.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oas.android.R
import com.oas.android.api.OasIncomeDay
import com.oas.android.api.OasIncomeHistory
import com.oas.android.api.OasIncomeItem
import com.oas.android.api.OasIncomeTrendPoint
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

// ---------------------------------------------------------------- panel entry

@Composable
fun IncomePanel(controller: OasController) {
    val scriptName = controller.activePreset
    LaunchedEffect(scriptName) {
        if (scriptName.isNotBlank()) controller.loadIncome()
    }
    DisposableEffect(Unit) {
        onDispose { controller.leaveIncome() }
    }

    if (scriptName.trim().isEmpty()) {
        IncomeMessageBox(label = "请选择脚本")
        return
    }
    val dates = controller.incomeDates
    val day = controller.incomeDay
    if (dates.isEmpty()) {
        when {
            controller.incomeDatesLoading -> IncomeMessageBox(label = "正在加载资产…", loading = true)
            controller.incomeError.isNotBlank() -> IncomeMessageBox(
                label = "资产加载失败",
                message = controller.incomeError.trim(),
                onRetry = { controller.refreshIncome() }
            )
            else -> IncomeMessageBox(
                label = "这一天还没有资产记录",
                onRetry = { controller.refreshIncome() }
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp)
    ) {
        item {
            IncomeDateBar(
                dates = dates,
                selectedDateKey = controller.incomeSelectedDate,
                loading = controller.incomeDatesLoading || controller.incomeDayLoading,
                onSelectDate = { controller.selectIncomeDate(it) },
                onRefresh = { controller.refreshIncome() }
            )
        }
        item {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (controller.incomeDatesLoading || controller.incomeDayLoading) {
                    LinearProgressIndicator(Modifier.fillMaxSize())
                }
            }
        }
        if (day == null) {
            item {
                Spacer(Modifier.height(46.dp))
                when {
                    controller.incomeDayLoading -> IncomeMessageBox(label = "正在加载资产…", loading = true)
                    controller.incomeError.isNotBlank() -> IncomeMessageBox(
                        label = "资产加载失败",
                        message = controller.incomeError.trim(),
                        onRetry = { controller.refreshIncome() }
                    )
                    else -> IncomeMessageBox(
                        label = "这一天还没有资产记录",
                        onRetry = { controller.refreshIncome() }
                    )
                }
            }
        } else {
            item {
                Spacer(Modifier.height(2.dp))
                IncomeMetaLine(day)
                Spacer(Modifier.height(10.dp))
                IncomeDayContent(controller, day)
            }
        }
    }
}

@Composable
private fun IncomeDayContent(controller: OasController, day: OasIncomeDay) {
    val coreItems = day.items.filter { it.name in incomeCoreFields }
    val otherItems = day.items.filter { it.name !in incomeCoreFields }
    val trendField = controller.incomeTrendField
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth < 236.dp) 1 else 2
        val gap = 7.dp
        val cardWidth = (maxWidth - gap * (columns - 1)) / columns
        Column(Modifier.fillMaxWidth()) {
            if (coreItems.isNotEmpty()) {
                IncomeItemGrid(
                    items = coreItems,
                    columns = columns,
                    cardWidth = cardWidth,
                    gap = gap,
                    core = true,
                    expandAfterGroup = true,
                    selectedTrendField = trendField,
                    controller = controller
                )
            }
            if (otherItems.isNotEmpty()) {
                if (coreItems.isNotEmpty()) Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "其他资源",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${otherItems.size} 项 · 按游戏内列表顺序",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(7.dp))
                IncomeItemGrid(
                    items = otherItems,
                    columns = columns,
                    cardWidth = cardWidth,
                    gap = gap,
                    core = false,
                    expandAfterGroup = false,
                    selectedTrendField = trendField,
                    controller = controller
                )
            }
            Spacer(Modifier.height(11.dp))
            Column(Modifier.fillMaxWidth()) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
                Spacer(Modifier.height(8.dp))
                Text(
                    "差值对比上一次执行快照（同日多次执行时对比同日上次）；未读取项显示「未读取」，不按 0 计算。",
                    fontSize = 10.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun IncomeItemGrid(
    items: List<OasIncomeItem>,
    columns: Int,
    cardWidth: Dp,
    gap: Dp,
    core: Boolean,
    expandAfterGroup: Boolean,
    selectedTrendField: String,
    controller: OasController
) {
    val hasSelectedItem = selectedTrendField.isNotEmpty() && items.any { it.name == selectedTrendField }
    Column(Modifier.fillMaxWidth()) {
        var first = true
        var trendPlaced = false
        var start = 0
        while (start < items.size) {
            val end = minOf(start + columns, items.size)
            val rowItems = items.subList(start, end)
            if (!first) Spacer(Modifier.height(gap))
            first = false
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                rowItems.forEach { item ->
                    val selected = item.name == selectedTrendField
                    val onTap = { controller.toggleIncomeTrend(item.name) }
                    if (core) {
                        CoreIncomeCard(item, selected, onTap, Modifier.width(cardWidth))
                    } else {
                        OtherIncomeCard(item, selected, onTap, Modifier.width(cardWidth))
                    }
                }
                if (rowItems.size < columns) {
                    repeat(columns - rowItems.size) { Spacer(Modifier.width(cardWidth)) }
                }
            }
            if (!expandAfterGroup && rowItems.any { it.name == selectedTrendField } && !trendPlaced) {
                if (!first) Spacer(Modifier.height(gap))
                first = false
                IncomeTrendSection(controller)
                trendPlaced = true
            }
            start = end
        }
        if (expandAfterGroup && hasSelectedItem && !trendPlaced) {
            if (!first) Spacer(Modifier.height(gap))
            first = false
            IncomeTrendSection(controller)
            trendPlaced = true
        }
    }
}

// ---------------------------------------------------------------- date bar

@Composable
private fun IncomeDateBar(
    dates: List<String>,
    selectedDateKey: String,
    loading: Boolean,
    onSelectDate: (String) -> Unit,
    onRefresh: () -> Unit
) {
    val preferred = selectedDateKey.ifEmpty { dates.first() }
    val visible = mutableListOf<String>()
    if (dates.contains(preferred) && !dates.take(3).contains(preferred)) visible.add(preferred)
    for (date in dates) {
        if (visible.size >= 3) break
        if (date !in visible) visible.add(date)
    }
    var menuOpen by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            visible.forEach { date ->
                IncomeDateChip(
                    label = if (date == incomeTodayKey()) "今天 · ${formatIncomeMonthDay(date)}" else formatIncomeMonthDay(date),
                    selected = date == selectedDateKey,
                    onTap = { onSelectDate(date) }
                )
            }
            if (dates.size > 3) {
                Box {
                    IncomeDateChip(
                        label = "更多",
                        selected = false,
                        trailing = true,
                        onTap = { menuOpen = true }
                    )
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        dates.forEach { date ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (date == incomeTodayKey()) "今天 · ${formatIncomeMonthDay(date)}" else formatIncomeMonthDay(date),
                                        fontWeight = if (date == selectedDateKey) FontWeight.Medium else FontWeight.Normal
                                    )
                                },
                                onClick = { menuOpen = false; onSelectDate(date) }
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        Surface(
            onClick = { if (!loading) onRefresh() },
            enabled = !loading,
            shape = RoundedCornerShape(8.dp),
            color = oasxSurface3(),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.size(32.dp)
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (loading) {
                    CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.8.dp)
                } else {
                    Icon(Icons.Default.Refresh, "刷新", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun IncomeDateChip(label: String, selected: Boolean, trailing: Boolean = false, onTap: () -> Unit) {
    val teal = oasxTeal()
    Surface(
        onClick = onTap,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) oasxTealDim() else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, teal.copy(alpha = 0.38f)) else null,
        modifier = Modifier.height(28.dp)
    ) {
        Row(
            Modifier.padding(horizontal = if (trailing) 8.dp else 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) teal else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
            if (trailing) {
                Spacer(Modifier.width(2.dp))
                Icon(
                    Icons.Default.KeyboardArrowDown,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------- meta line

/** Baseline label: same day → "同日上次 HH:mm"; earlier day → "MM-DD HH:mm"; no time → date only. */
private fun incomeBaselineLabel(day: OasIncomeDay): String {
    val baselineDate = day.baselineDate.trim()
    if (baselineDate.isEmpty()) return "暂无对比基准"
    val baselineTime = day.baselineCollectedAt.trim()
    val time = formatIncomeTimeOfDay(baselineTime)
    if (baselineDate == day.date.trim()) {
        return if (time.isEmpty()) "同日上次" else "同日上次 $time"
    }
    return if (time.isNotEmpty()) formatIncomeCollectedAt(baselineTime) else formatIncomeMonthDay(baselineDate)
}

@Composable
private fun IncomeMetaLine(day: OasIncomeDay) {
    val base = MaterialTheme.colorScheme.onSurfaceVariant
    val strong = MaterialTheme.colorScheme.onSurface
    Text(
        buildAnnotatedString {
            append("采集于 ")
            withStyle(SpanStyle(color = strong)) { append(formatIncomeCollectedAt(day.collectedAt)) }
            append(" · 对比 ")
            withStyle(SpanStyle(color = strong)) { append(incomeBaselineLabel(day)) }
        },
        fontSize = 10.5.sp,
        color = base,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

// ---------------------------------------------------------------- cards

@Composable
private fun IncomeIconBox(field: String, size: Dp) {
    val res = incomeIconRes[field]
    Box(
        modifier = Modifier.size(size).background(oasxSurface3(), RoundedCornerShape(size * 0.24f)),
        contentAlignment = Alignment.Center
    ) {
        if (res != null) {
            Image(
                painter = painterResource(res),
                contentDescription = incomeFieldLabel(field),
                modifier = Modifier.fillMaxSize().padding(size * 0.06f)
            )
        }
    }
}

@Composable
private fun CoreIncomeCard(item: OasIncomeItem, selected: Boolean, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val teal = oasxTeal()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) oasxTealDim() else oasxPanel(),
        border = BorderStroke(1.dp, if (selected) teal.copy(alpha = 0.38f) else MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onTap).padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IncomeIconBox(item.name, 32.dp)
            Spacer(Modifier.width(7.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        incomeFieldLabel(item.name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        color = if (selected) teal else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        if (selected) Icons.Default.KeyboardArrowUp else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        null,
                        tint = if (selected) teal else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(12.dp)
                    )
                }
                Spacer(Modifier.height(1.dp))
                if (item.isUnread) {
                    Text(
                        "未读取",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        formatIncomeDisplayNumber(item.value),
                        maxLines = 1,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Spacer(Modifier.height(1.dp))
                Text(
                    formatIncomeDelta(item.delta),
                    maxLines = 1,
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = if (item.delta == null || item.delta == 0) FontWeight.Normal else FontWeight.Medium,
                    color = incomeDeltaColor(item.delta)
                )
            }
        }
    }
}

@Composable
private fun OtherIncomeCard(item: OasIncomeItem, selected: Boolean, onTap: () -> Unit, modifier: Modifier = Modifier) {
    val teal = oasxTeal()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) oasxTealDim() else oasxPanel().copy(alpha = 0.72f),
        border = BorderStroke(
            1.dp,
            if (selected) teal.copy(alpha = 0.38f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f)
        )
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onTap).padding(horizontal = 7.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IncomeIconBox(item.name, 26.dp)
            Spacer(Modifier.width(6.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        incomeFieldLabel(item.name),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = if (selected) teal else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(3.dp))
                    Icon(
                        if (selected) Icons.Default.KeyboardArrowUp else Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        null,
                        tint = if (selected) teal else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(11.dp)
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                    Text(
                        if (item.isUnread) "未读取" else formatIncomeDisplayNumber(item.value),
                        maxLines = 1,
                        fontSize = if (item.isUnread) 11.sp else 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (item.isUnread) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        formatIncomeDelta(item.delta),
                        maxLines = 1,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (item.delta == null || item.delta == 0) FontWeight.Normal else FontWeight.Medium,
                        color = incomeDeltaColor(item.delta)
                    )
                }
            }
        }
    }
}

