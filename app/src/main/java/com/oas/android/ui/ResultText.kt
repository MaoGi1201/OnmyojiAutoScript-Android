// OASX config_collection_panel.dart, active_config_panel.dart & log_center_panel.dart adapted for native Android.
package com.oas.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import android.content.res.Configuration
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.oas.android.R
import org.json.JSONObject

fun resultStatusText(status: String): String = when(status) {
    "finished" -> "已完成"
    "cancelled" -> "已停止"
    "failed" -> "失败"
    "stuck" -> "疑似卡死"
    "game_stuck" -> "画面卡死"
    "takeover" -> "需要人工处理"
    "fatal", "game_bug", "page_unknown" -> "运行异常"
    "restarting" -> "游戏未运行"
    else -> status
}

fun resultText(raw: String, labels: JSONObject? = null): String {
    if(raw.isBlank()) return "最近一次还没有运行记录"
    fun labelOf(name: String): String =
        if(name.isBlank()) "" else labels?.optString(name, name)?.takeIf { it.isNotBlank() } ?: name
    return try {
        val value = JSONObject(raw)
        val status = resultStatusText(value.optString("status"))
        val runs = value.optJSONArray("runs")?.let { list ->
            (0 until list.length()).joinToString("\n") {
                val entry = list.getJSONObject(it)
                "• ${labelOf(entry.optString("task"))} · ${resultStatusText(entry.optString("status"))}"
            }
        }.orEmpty()
        listOfNotNull(
            labelOf(value.optString("task")).takeIf { it.isNotBlank() }?.let { "$it · $status" } ?: status,
            value.optString("detail").takeIf { it.isNotBlank() },
            runs.takeIf { it.isNotBlank() }
        ).joinToString("\n")
    } catch(_: Exception) { raw }
}
