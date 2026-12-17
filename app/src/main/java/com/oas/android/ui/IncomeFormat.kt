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

internal val incomeCoreFields = setOf("gold", "jade", "ap", "mystery_amulet")

internal val incomeIconRes: Map<String, Int> = mapOf(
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

internal val incomeFieldLabels: Map<String, String> = mapOf(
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

internal fun incomeFieldLabel(field: String): String = incomeFieldLabels[field] ?: field

// ---------------------------------------------------------------- formatting (OASX script_income_models)

internal fun formatIncomeNumber(value: Int): String {
    val negative = value < 0
    val digits = abs(value).toString()
    val out = StringBuilder()
    for (index in digits.indices) {
        if (index > 0 && (digits.length - index) % 3 == 0) out.append(',')
        out.append(digits[index])
    }
    return if (negative) "-$out" else out.toString()
}

internal fun formatIncomeScaled(value: Int, unit: Int): String {
    val negative = value < 0
    var text = String.format(java.util.Locale.US, "%.2f", abs(value).toDouble() / unit)
    if (text.contains('.')) {
        text = text.replace(Regex("0+$"), "").replace(Regex("\\.$"), "")
    }
    return if (negative) "-$text" else text
}

internal fun formatIncomeDisplayNumber(value: Int): String {
    val absolute = abs(value)
    if (absolute >= 100_000_000) return "${formatIncomeScaled(value, 100_000_000)}亿"
    if (absolute >= 10_000) {
        val text = formatIncomeScaled(value, 10_000)
        if (text.endsWith("10000")) return "${formatIncomeScaled(value, 100_000_000)}亿"
        return "${text}万"
    }
    return formatIncomeNumber(value)
}

internal fun formatIncomeDelta(delta: Int?): String = when {
    delta == null -> "—"
    delta > 0 -> "+${formatIncomeDisplayNumber(delta)}"
    else -> formatIncomeDisplayNumber(delta)
}

internal fun formatIncomeCollectedAt(raw: String): String {
    val text = raw.trim()
    if (text.isEmpty()) return "—"
    return if (Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}").containsMatchIn(text)) text.substring(5, 16) else text
}

/** Returns `HH:mm` for `YYYY-MM-DD HH:mm[:ss]` timestamps; other values return an empty string. */
internal fun formatIncomeTimeOfDay(raw: String): String {
    val text = raw.trim()
    return if (Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}").containsMatchIn(text)) text.substring(11, 16) else ""
}

internal fun formatIncomeMonthDay(dateKey: String): String {
    val text = dateKey.trim()
    return if (Regex("^\\d{4}-\\d{2}-\\d{2}$").matches(text)) text.substring(5) else text
}

internal fun incomeTodayKey(): String = LocalDate.now().toString()

internal fun buildIncomeTrendPoints(history: OasIncomeHistory, field: String): List<OasIncomeTrendPoint> {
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
internal fun incomeDeltaColor(delta: Int?): Color = when {
    delta == null || delta == 0 -> MaterialTheme.colorScheme.onSurfaceVariant
    delta > 0 -> oasxTeal()
    else -> oasxRed()
}
