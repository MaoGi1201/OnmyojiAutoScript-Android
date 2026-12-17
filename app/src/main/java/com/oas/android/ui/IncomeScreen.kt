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

private val incomeCoreFields = setOf("gold", "jade", "ap", "mystery_amulet")

private val incomeIconRes: Map<String, Int> = mapOf(
    "gold" to R.drawable.ic_income_gold,
    "jade" to R.drawable.ic_income_jade,
    "ap" to R.drawable.ic_income_ap,
    "soul_jade" to R.drawable.ic_income_soul_jade,
    "mystery_amulet" to R.drawable.ic_income_mystery_amulet,
    "present_amulet" to R.drawable.ic_income_present_amulet,
    "gold_ofuda" to R.drawable.ic_income_gold_ofuda,
    "ofuda" to R.drawable.ic_income_ofuda,
    "sca_orochi_scales" to R.drawable.ic_income_sca_orochi_scales,
    "sca_reverse_scale" to R.drawable.ic_income_sca_reverse_scale,
    "sca_demon_souls" to R.drawable.ic_income_sca_demon_souls,
    "sca_picture_book" to R.drawable.ic_income_sca_picture_book,
    "spirit_key" to R.drawable.ic_income_spirit_key,
    "obsession_ticket" to R.drawable.ic_income_obsession_ticket,
    "sakura_mochi" to R.drawable.ic_income_sakura_mochi,
    "hyakki_ticket" to R.drawable.ic_income_hyakki_ticket,
)

private val incomeFieldLabels: Map<String, String> = mapOf(
    "gold" to "金币",
    "jade" to "勾玉",
    "ap" to "体力",
    "soul_jade" to "魂玉",
    "mystery_amulet" to "神秘的符咒",
    "present_amulet" to "现世符咒",
    "gold_ofuda" to "金御札",
    "ofuda" to "御札",
    "sca_orochi_scales" to "八岐大蛇鳞片",
    "sca_reverse_scale" to "大蛇的逆鳞",
    "sca_demon_souls" to "逢魔之魂",
    "sca_picture_book" to "被遗忘的绘本",
    "spirit_key" to "御灵境之钥",
    "obsession_ticket" to "痴念之券",
    "sakura_mochi" to "樱饼",
    "hyakki_ticket" to "百鬼夜行门票",
)

private fun incomeFieldLabel(field: String): String = incomeFieldLabels[field] ?: field

// ---------------------------------------------------------------- formatting (OASX script_income_models)

private fun formatIncomeNumber(value: Int): String {
    val negative = value < 0
    val digits = abs(value).toString()
    val out = StringBuilder()
    for (index in digits.indices) {
        if (index > 0 && (digits.length - index) % 3 == 0) out.append(',')
        out.append(digits[index])
    }
    return if (negative) "-$out" else out.toString()
}

private fun formatIncomeScaled(value: Int, unit: Int): String {
    val negative = value < 0
    var text = String.format(java.util.Locale.US, "%.2f", abs(value).toDouble() / unit)
    if (text.contains('.')) {
        text = text.replace(Regex("0+$"), "").replace(Regex("\\.$"), "")
    }
    return if (negative) "-$text" else text
}

private fun formatIncomeDisplayNumber(value: Int): String {
    val absolute = abs(value)
    if (absolute >= 100_000_000) return "${formatIncomeScaled(value, 100_000_000)}亿"
    if (absolute >= 10_000) {
        val text = formatIncomeScaled(value, 10_000)
        if (text.endsWith("10000")) return "${formatIncomeScaled(value, 100_000_000)}亿"
        return "${text}万"
    }
    return formatIncomeNumber(value)
}

private fun formatIncomeDelta(delta: Int?): String = when {
    delta == null -> "—"
    delta > 0 -> "+${formatIncomeDisplayNumber(delta)}"
    else -> formatIncomeDisplayNumber(delta)
}

private fun formatIncomeCollectedAt(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return "—"
    return if (Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}").containsMatchIn(text)) text.substring(5, 16) else text
}

/** Returns `HH:mm` for `YYYY-MM-DD HH:mm[:ss]` timestamps; other values return an empty string. */
private fun formatIncomeTimeOfDay(raw: String): String {
    val text = raw.trim()
    return if (Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}").containsMatchIn(text)) text.substring(11, 16) else ""
}

private fun formatIncomeMonthDay(dateKey: String): String {
    val text = dateKey.trim()
    return if (Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(text)) text.substring(5) else text
}

private fun incomeTodayKey(): String = LocalDate.now().toString()

private fun buildIncomeTrendPoints(history: OasIncomeHistory, field: String): List<OasIncomeTrendPoint> {
    val points = mutableListOf<OasIncomeTrendPoint>()
    for (record in history.records) {
        val value = record.values[field] ?: continue
        if (value < 0) continue
        val previous = if (points.isEmpty()) null else points.last().value
        points.add(OasIncomeTrendPoint(record.date, value, if (previous == null) null else value - previous))
    }
    return points
}

@Composable
private fun incomeDeltaColor(delta: Int?): Color = when {
    delta == null || delta == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
    delta > 0 -> oasxTeal()
    else -> oasxRed()
}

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

// ---------------------------------------------------------------- trend block

@Composable
private fun IncomeTrendSection(controller: OasController) {
    val field = controller.incomeTrendField
    if (field.isEmpty()) return
    var detailsExpanded by remember(field) { mutableStateOf(false) }
    val history = controller.incomeTrendHistory
    val loading = controller.incomeTrendLoading
    val error = controller.incomeTrendError

    Column(
        Modifier.fillMaxWidth()
            .background(oasxSurface3(), RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
            .padding(start = 10.dp, top = 8.dp, end = 8.dp, bottom = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${incomeFieldLabel(field)} · 近 7 天趋势",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Row(
                Modifier.clickable { controller.collapseIncomeTrend() }.padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("收起", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(
                    Icons.Default.KeyboardArrowUp,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        when {
            loading -> TrendStateBox(label = "正在加载走势…", loading = true)
            error.trim().isNotEmpty() -> TrendStateBox(
                label = "走势加载失败",
                message = error.trim(),
                onRetry = { controller.retryIncomeTrend() }
            )
            history == null -> TrendStateBox(label = "近 7 天暂无该资产记录")
            else -> IncomeTrendContent(
                history = history,
                field = field,
                detailsExpanded = detailsExpanded,
                onToggleDetails = { detailsExpanded = !detailsExpanded }
            )
        }
    }
}

@Composable
private fun IncomeTrendContent(
    history: OasIncomeHistory,
    field: String,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit
) {
    val points = remember(history, field) { buildIncomeTrendPoints(history, field) }
    if (points.isEmpty()) {
        TrendStateBox(label = "近 7 天暂无该资产记录")
        return
    }
    val latest = points.last().value
    val weekChange = if (points.size > 1) points.last().value - points.first().value else null
    Column(Modifier.fillMaxWidth()) {
        Text(
            "近 ${history.days} 天 · ${formatIncomeMonthDay(history.start)} ~ ${formatIncomeMonthDay(history.end)} · 有记录 ${points.size} 天",
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column {
                Text("最新", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(1.dp))
                Text(
                    formatIncomeDisplayNumber(latest),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text("近 7 天变化", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(2.dp))
                Text(
                    formatIncomeDelta(weekChange),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 15.sp,
                    color = incomeDeltaColor(weekChange)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        IncomeTrendChart(points = points, height = 150.dp)
        Spacer(Modifier.height(6.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.75f))
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggleDetails).padding(vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "每日明细",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            Text("${points.size} 天", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(2.dp))
            Icon(
                if (detailsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp)
            )
        }
        if (detailsExpanded) {
            points.reversed().forEach { point ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        formatIncomeMonthDay(point.date),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.width(42.dp)
                    )
                    Text(
                        formatIncomeDisplayNumber(point.value),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        formatIncomeDelta(point.change),
                        maxLines = 1,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = incomeDeltaColor(point.change)
                    )
                }
            }
        }
    }
}

@Composable
private fun TrendStateBox(label: String, message: String = "", loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 22.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.2.dp)
            Spacer(Modifier.height(10.dp))
        }
        Text(
            label,
            textAlign = TextAlign.Center,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (message.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                message,
                textAlign = TextAlign.Center,
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (onRetry != null) {
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun IncomeMessageBox(label: String, message: String = "", loading: Boolean = false, onRetry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.6.dp)
                Spacer(Modifier.height(14.dp))
            }
            Text(
                label,
                textAlign = TextAlign.Center,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (message.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    message,
                    textAlign = TextAlign.Center,
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (onRetry != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text("重试") }
            }
        }
    }
}

// ---------------------------------------------------------------- chart (fl_chart LineChart equivalent)

@Composable
private fun IncomeTrendChart(points: List<OasIncomeTrendPoint>, height: Dp) {
    val text3 = MaterialTheme.colorScheme.onSurfaceVariant
    val teal = oasxTeal()
    val panel = oasxPanel()
    val border = MaterialTheme.colorScheme.outlineVariant
    val tooltipBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val tooltipText = MaterialTheme.colorScheme.onSurface
    val density = LocalDensity.current
    var touchedIndex by remember(points) { mutableStateOf<Int?>(null) }

    if (points.isEmpty()) {
        Box(Modifier.fillMaxWidth().height(height), contentAlignment = Alignment.Center) {
            Text("近 7 天暂无该资产记录", fontSize = 12.sp, color = text3)
        }
        return
    }

    val values = points.map { it.value }
    val minValue = values.min()
    val maxValue = values.max()
    var span = abs(maxValue - minValue).toDouble()
    if (span == 0.0) span = max(1.0, abs(maxValue).toDouble())
    val pad = max(1.0, span * 0.2)
    val minY = max(0.0, floor(minValue - pad))
    val maxY = ceil(maxValue + pad)
    val interval = max(1.0, (maxY - minY) / 3.0)
    val singlePoint = points.size == 1
    val labelSizePx = with(density) { 9.sp.toPx() }

    Canvas(
        Modifier.fillMaxWidth().height(height).pointerInput(points) {
            detectTapGestures { offset ->
                val left = with(density) { 56.dp.toPx() }
                val right = with(density) { 6.dp.toPx() }
                val plotWidth = (size.width - left - right).coerceAtLeast(1f)
                val index = if (points.size == 1) 0 else {
                    val ratio = ((offset.x - left) / plotWidth).coerceIn(0f, 1f)
                    (ratio * (points.size - 1)).roundToInt().coerceIn(0, points.size - 1)
                }
                touchedIndex = if (touchedIndex == index) null else index
            }
        }
    ) {
        val leftPad = 56.dp.toPx()
        val rightPad = 6.dp.toPx()
        val topPad = 8.dp.toPx()
        val bottomPad = 20.dp.toPx()
        val x0 = leftPad
        val x1 = size.width - rightPad
        val y0 = topPad
        val y1 = size.height - bottomPad
        fun xFor(index: Int): Float = if (singlePoint) (x0 + x1) / 2f else x0 + (x1 - x0) * index / (points.size - 1)
        fun yFor(value: Int): Float = (y1 - (value - minY) / (maxY - minY) * (y1 - y0)).toFloat()

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = text3.toArgb()
            textSize = labelSizePx
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        // horizontal grid + y axis labels
        var tick = minY
        var guard = 0
        while (tick <= maxY + 0.0001 && guard < 16) {
            val y = (y1 - (tick - minY) / (maxY - minY) * (y1 - y0)).toFloat()
            drawLine(border.copy(alpha = 0.55f), Offset(x0, y), Offset(x1, y), strokeWidth = 1.dp.toPx())
            val label = formatIncomeDisplayNumber(tick.roundToInt())
            val width = labelPaint.measureText(label)
            drawContext.canvas.nativeCanvas.drawText(label, x0 - 4.dp.toPx() - width, y + labelSizePx * 0.35f, labelPaint)
            tick += interval
            guard++
        }
        // line path
        val linePath = Path()
        val first = Offset(xFor(0), yFor(points[0].value))
        linePath.moveTo(first.x, first.y)
        if (points.size > 2) {
            for (index in 0 until points.size - 1) {
                val p0 = Offset(xFor(index), yFor(points[index].value))
                val p1 = Offset(xFor(index + 1), yFor(points[index + 1].value))
                val dx = (p1.x - p0.x) * 0.33f
                linePath.cubicTo(p0.x + dx, p0.y, p1.x - dx, p1.y, p1.x, p1.y)
            }
        } else {
            for (index in 1 until points.size) {
                linePath.lineTo(xFor(index), yFor(points[index].value))
            }
        }
        // area fill
        val areaPath = Path().apply {
            addPath(linePath)
            lineTo(xFor(points.size - 1), y1)
            lineTo(xFor(0), y1)
            close()
        }
        drawPath(areaPath, teal.copy(alpha = 0.12f))
        drawPath(linePath, teal, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
        // dots
        for (index in points.indices) {
            val center = Offset(xFor(index), yFor(points[index].value))
            drawCircle(teal, radius = 3.dp.toPx(), center = center)
            drawCircle(panel, radius = 3.dp.toPx(), center = center, style = Stroke(width = 1.5.dp.toPx()))
        }
        // x labels
        if (!singlePoint) {
            for (index in points.indices) {
                val label = formatIncomeMonthDay(points[index].date)
                val width = labelPaint.measureText(label)
                val x = (xFor(index) - width / 2f).coerceIn(0f, size.width - width)
                drawContext.canvas.nativeCanvas.drawText(label, x, y1 + 15.dp.toPx(), labelPaint)
            }
        }
        // tooltip for the touched point
        val touched = touchedIndex
        if (touched != null && touched in points.indices) {
            val point = points[touched]
            val cx = xFor(touched)
            val cy = yFor(point.value)
            val title = "${formatIncomeMonthDay(point.date)}  ${formatIncomeDisplayNumber(point.value)}"
            val boxWidth = labelPaint.measureText(title) + 20.dp.toPx()
            val boxHeight = labelSizePx + 12.dp.toPx()
            val bx = (cx - boxWidth / 2f).coerceIn(0f, size.width - boxWidth)
            val by = (cy - boxHeight - 8.dp.toPx()).coerceAtLeast(0f)
            drawRoundRect(
                color = tooltipBg,
                topLeft = Offset(bx, by),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx())
            )
            drawRoundRect(
                color = border,
                topLeft = Offset(bx, by),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                style = Stroke(width = 1.dp.toPx())
            )
            labelPaint.color = tooltipText.toArgb()
            drawContext.canvas.nativeCanvas.drawText(
                title,
                bx + 10.dp.toPx(),
                by + 8.dp.toPx() + labelSizePx,
                labelPaint
            )
            labelPaint.color = text3.toArgb()
        }
    }
}
