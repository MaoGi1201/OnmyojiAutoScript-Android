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

// ---------------------------------------------------------------- trend block

@Composable
internal fun IncomeTrendSection(controller: OasController) {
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
internal fun TrendStateBox(label: String, message: String = "", loading: Boolean = false, onRetry: (() -> Unit)? = null) {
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
internal fun IncomeMessageBox(label: String, message: String = "", loading: Boolean = false, onRetry: (() -> Unit)? = null) {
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
