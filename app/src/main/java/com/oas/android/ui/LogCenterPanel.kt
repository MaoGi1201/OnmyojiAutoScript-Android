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

@Composable
internal fun LogCenterPanel(controller: OasController) {
    var logTab by rememberSaveable { mutableIntStateOf(0) }
    var wrapLines by rememberSaveable { mutableStateOf(true) }
    var autoScroll by rememberSaveable { mutableStateOf(true) }
    // Shizuku failures are buried under task output; this narrows the info tab to the
    // [连接] diagnostics that DeviceSession emits along the whole connect path.
    var connOnly by rememberSaveable { mutableStateOf(false) }
    var previewImagePath by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val context = LocalContext.current

    val infoLines = remember(controller.logLines, controller.message, connOnly) {
        val all = if(controller.logLines.isNotEmpty()) controller.logLines
                  else listOfNotNull(controller.message.takeIf { it.isNotBlank() })
        if(connOnly) all.filter { it.contains("[连接]") } else all
    }
    LaunchedEffect(infoLines.size, autoScroll, logTab) {
        if(logTab == 0 && autoScroll && infoLines.isNotEmpty()) {
            listState.scrollToItem(infoLines.lastIndex)
        }
    }
    LaunchedEffect(logTab) {
        // Tab 1 reads the log cursor window (OASX: GET /logs/{script_name}) and then follows
        // the live append stream (Binder form of /logs/{script}/stream); tab 2 the error
        // records (GET /logs/errors). Both only load when opened.
        if(logTab == 1) controller.openHistory() else controller.stopHistoryStream()
        if(logTab == 2) controller.refreshErrorLogs()
    }
    DisposableEffect(Unit) {
        onDispose { controller.stopHistoryStream() }
    }

    val selectedError = controller.selectedError
    val showTextActions = logTab != 2 || selectedError != null

    OasxPanel(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("信息", "历史", "错误").forEachIndexed { index, label ->
                LogTabChip(label = label, selected = logTab == index, onClick = { logTab = index })
                Spacer(Modifier.width(6.dp))
            }
            Spacer(Modifier.weight(1f))
            if(showTextActions) {
                LogIconButton(
                    iconRes = R.drawable.ic_oasx_wrap_text,
                    tooltip = "自动换行",
                    active = wrapLines,
                    onClick = { wrapLines = !wrapLines }
                )
            }
            if(logTab == 0) {
                LogIconButton(
                    iconRes = R.drawable.ic_oasx_auto_scroll,
                    tooltip = "自动滚动",
                    active = autoScroll,
                    onClick = { autoScroll = !autoScroll }
                )
                LogIconButton(
                    iconRes = R.drawable.ic_oasx_filter_list,
                    tooltip = if(connOnly) "显示全部日志" else "只看连接诊断",
                    active = connOnly,
                    onClick = { connOnly = !connOnly }
                )
            } else if(logTab == 2 && selectedError == null) {
                LogIconButton(
                    iconRes = R.drawable.ic_oasx_upload,
                    tooltip = "刷新错误日志",
                    active = false,
                    onClick = controller::refreshErrorLogs
                )
            }
            if(showTextActions) {
                LogIconButton(
                    iconRes = R.drawable.ic_oasx_copy,
                    tooltip = "复制日志",
                    active = false,
                    onClick = {
                        val text = when {
                            logTab == 0 -> infoLines.joinToString("\n")
                            logTab == 1 -> controller.historyLines.joinToString("\n")
                            else -> selectedError?.logText.orEmpty()
                        }
                        val manager = context.getSystemService(ClipboardManager::class.java)
                        manager?.setPrimaryClip(ClipData.newPlainText("OASA Log", text))
                        controller.notify("已复制日志")
                    }
                )
            }
            // Info tab has no delete button (rolling buffer); History follows OASX
            // (read-only cursor window); only error records can be deleted.
            when(logTab) {
                0, 1 -> Unit
                else -> LogIconButton(
                    iconRes = R.drawable.ic_oasx_delete,
                    tooltip = if(selectedError != null) "删除这条报错记录" else "删除全部报错记录",
                    active = false,
                    enabled = controller.errorLogs.isNotEmpty(),
                    onClick = {
                        if(selectedError != null) controller.deleteErrorLog(selectedError.item.id)
                        else controller.deleteErrorLog(null)
                    }
                )
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp)) {
            if(logTab == 0) {
                if(infoLines.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(if(connOnly) "暂无连接诊断，连接一次 Shizuku 再看" else "暂无运行日志",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                } else {
                    val hScroll = rememberScrollState()
                    val modifier = if(wrapLines) Modifier.fillMaxSize() else Modifier.fillMaxSize().horizontalScroll(hScroll)
                    SelectionContainer {
                        LazyColumn(
                            state = listState,
                            modifier = modifier,
                            contentPadding = PaddingValues(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            items(infoLines) { line ->
                                OasxLogLineText(line = line, wrapLines = wrapLines)
                            }
                        }
                    }
                }
            } else if(logTab == 1) {
                HistoryLogPanel(controller = controller, wrapLines = wrapLines)
            } else if(selectedError != null) {
                ErrorLogDetailPanel(
                    detail = selectedError,
                    wrapLines = wrapLines,
                    exporting = controller.exportingErrorMarkdown,
                    onBack = controller::closeErrorLog,
                    onExportMarkdown = { controller.exportErrorLogMarkdown(selectedError) },
                    onOpenImage = { previewImagePath = it }
                )
            } else {
                ErrorLogListPanel(controller)
            }
        }
    }
    }

    previewImagePath?.let { path ->
        ErrorImagePreviewDialog(path = path, onDismiss = { previewImagePath = null })
    }

}

/**
 * History tab: GET /logs/{script_name} cursor window plus the live append stream
 * (Binder form of GET /logs/{script}/stream, docs/oasx-contract.md §4.2).
 * Opening loads the newest tail; "加载更早的日志" follows `older_cursor` backwards while
 * the poll loop keeps appending ready/append/rotate events like the desktop SSE.
 */
@Composable
private fun HistoryLogPanel(controller: OasController, wrapLines: Boolean) {
    val listState = rememberLazyListState()
    val atBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            info.visibleItemsInfo.isEmpty() || info.visibleItemsInfo.last().index >= info.totalItemsCount - 1
        }
    }
    val followBottom = atBottom
    LaunchedEffect(controller.historyLines.size) {
        if(controller.historyLines.isNotEmpty() && followBottom) {
            val offset = if(controller.historyHasOlder) 1 else 0
            listState.scrollToItem(controller.historyLines.lastIndex + offset)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    when {
                        controller.historyLoading -> "正在读取日志…"
                        controller.historyStreaming -> "日志窗口 · 实时追加"
                        else -> "日志窗口"
                    },
                    fontSize = 12.sp,
                    color = oasxText2()
                )
                if(controller.historyStreamError.isNotBlank()) {
                    Text(
                        controller.historyStreamError,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                "${controller.historyLines.size} 行",
                fontSize = 11.sp,
                color = oasxText3()
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp)) {
            when {
                controller.historyLines.isEmpty() && controller.historyLoading ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        LoadingPanel("正在读取日志…")
                    }
                controller.historyLines.isEmpty() ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("暂无日志文件", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                else -> SelectionContainer {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        // Older windows load upwards, so the button sits at the top.
                        if(controller.historyHasOlder) {
                            item {
                                TextButton(
                                    onClick = { controller.loadMoreHistory() },
                                    enabled = !controller.historyLoading,
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("加载更早的日志", fontSize = 12.sp) }
                            }
                        }
                        items(controller.historyLines) { line ->
                            OasxLogLineText(line = line, wrapLines = wrapLines)
                        }
                    }
                }
            }
        }
    }
}

/** OASX `_LogTabChip`: a 26dp pill, teal-tinted when it is the active segment. */
@Composable
private fun LogTabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val teal = oasxTeal()
    Surface(
        onClick = onClick,
        modifier = Modifier.height(OasDesignTokens.Size.chip),
        shape = RoundedCornerShape(999.dp),
        color = if(selected) oasxTealDim() else Color.Transparent,
        border = BorderStroke(1.dp, if(selected) teal.copy(alpha = 0.45f) else oasxBorder())
    ) {
        Box(Modifier.padding(horizontal = 12.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 11.5.sp,
                fontWeight = if(selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if(selected) teal else oasxText2()
            )
        }
    }
}

/** OASX `_LogIconButton`: 28dp square, surface2 fill, 1px border, 15dp glyph. */
@Composable
private fun LogIconButton(
    iconRes: Int,
    tooltip: String,
    active: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.padding(start = 6.dp).size(OasDesignTokens.Size.iconButton),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = oasxSurface2(),
        border = BorderStroke(1.dp, oasxBorder())
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(iconRes),
                tooltip,
                modifier = Modifier.size(15.dp),
                tint = when {
                    !enabled -> oasxText3().copy(alpha = 0.4f)
                    active -> oasxTeal()
                    else -> oasxText2()
                }
            )
        }
    }
}

@Composable
private fun ErrorLogListPanel(controller: OasController) {
    if(controller.errorLogsLoading && controller.errorLogs.isEmpty()) {
        LoadingPanel("正在读取错误日志…")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
        if(controller.errorLogs.isEmpty()) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                    Text("暂无报错记录", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            items(controller.errorLogs, key = { it.id }) { item ->
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { controller.openErrorLog(item.id) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(item.taskLabel.ifBlank { "异常" }, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("· ${item.imageCount} 张图", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            if(item.config.isNotBlank()) "${item.config} · ${item.timeText}" else item.timeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                        if(item.summary.isNotBlank()) {
                            Text(
                                item.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
        }
        item {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text("最近运行结果", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(4.dp))
                SelectionContainer {
                    Text(resultText(controller.lastResult, controller.labels), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}

@Composable
private fun ErrorLogDetailPanel(
    detail: ErrorLogDetail,
    wrapLines: Boolean,
    exporting: Boolean,
    onBack: () -> Unit,
    onExportMarkdown: () -> Unit,
    onOpenImage: (String) -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回错误列表")
            }
            Column(Modifier.weight(1f)) {
                Text(detail.item.taskLabel.ifBlank { "错误详情" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if(detail.item.config.isNotBlank()) "${detail.item.config} · ${detail.item.timeText}" else detail.item.timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if(detail.item.summary.isNotBlank()) {
                    Text(
                        detail.item.summary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            OutlinedButton(
                onClick = onExportMarkdown,
                enabled = !exporting,
                shape = RoundedCornerShape(8.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp).padding(end = 6.dp)
            ) {
                Text(if(exporting) "导出中…" else "导出 MD", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        if(detail.imagePaths.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().height(156.dp),
                contentPadding = PaddingValues(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(detail.imagePaths, key = { it }) { path ->
                    ErrorThumbnailCard(path = path, onClick = { onOpenImage(path) })
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        }
        val hScroll = rememberScrollState()
        val vScroll = rememberScrollState()
        val textMod = if(wrapLines) {
            Modifier.weight(1f).fillMaxWidth().verticalScroll(vScroll).padding(10.dp)
        } else {
            Modifier.weight(1f).fillMaxWidth().verticalScroll(vScroll).horizontalScroll(hScroll).padding(10.dp)
        }
        SelectionContainer(modifier = textMod) {
            val lines = remember(detail.logText) {
                if(detail.logText.isBlank()) listOf("无日志内容") else detail.logText.lines()
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                lines.forEach { line ->
                    OasxLogLineText(line = line, wrapLines = wrapLines)
                }
            }
        }
    }
}

@Composable
internal fun OasxLogLineText(line: String, wrapLines: Boolean) {
    val isDark = MaterialTheme.colorScheme.background.red < 0.5f
    val annotated = remember(line, isDark) { buildOasxLogSpan(line, isDark) }
    Text(
        text = annotated,
        style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontFeatureSettings = "tnum",
            lineHeight = MaterialTheme.typography.bodySmall.lineHeight * 1.15f
        ),
        softWrap = wrapLines
    )
}

private fun buildOasxLogSpan(source: String, isDark: Boolean) = buildAnnotatedString {
    val value = source.trimEnd('\r', '\n')
    if(value.length > 2000) {
        append(value)
        return@buildAnnotatedString
    }
    val cyan = if(isDark) Color(0xFF26C6DA) else Color(0xFF00838F)
    val infoBlue = if(isDark) Color(0xFF64B5F6) else Color(0xFF376D88)
    val warnYellow = if(isDark) Color(0xFFFFD54F) else Color(0xFFE65100)
    val errRed = if(isDark) Color(0xFFEF5350) else Color(0xFFD32F2F)
    val okGreen = if(isDark) Color(0xFF8BC34A) else Color(0xFF558B2F)
    val nonePurple = if(isDark) Color(0xFFCE93D8) else Color(0xFF7B1FA2)

    val isHeading = value.contains("<<<") && value.contains(">>>")
    val tokenStyles = listOf(
        "CRITICAL" to SpanStyle(color = errRed, fontWeight = FontWeight.Bold),
        "WARNING" to SpanStyle(color = warnYellow, fontWeight = FontWeight.SemiBold),
        "ERROR" to SpanStyle(color = errRed, fontWeight = FontWeight.Bold),
        "INFO" to SpanStyle(color = infoBlue, fontWeight = FontWeight.SemiBold),
        "True" to SpanStyle(color = okGreen),
        "False" to SpanStyle(color = errRed),
        "None" to SpanStyle(color = nonePurple)
    )
    fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'
    fun isDigits(s: String, start: Int, len: Int): Boolean {
        if(start + len > s.length) return false
        for(k in 0 until len) if(!s[start + k].isDigit()) return false
        return true
    }
    fun timeLen(s: String, idx: Int): Int {
        // YYYY-MM-DD HH:mm:ss.SSS or YYYY-MM-DD HH:mm:ss
        if(idx + 19 <= s.length && isDigits(s, idx, 4) && s[idx + 4] == '-' && isDigits(s, idx + 5, 2) &&
            s[idx + 7] == '-' && isDigits(s, idx + 8, 2) && s[idx + 10] == ' ' &&
            isDigits(s, idx + 11, 2) && s[idx + 13] == ':' && isDigits(s, idx + 14, 2) &&
            s[idx + 16] == ':' && isDigits(s, idx + 17, 2)) {
            return if(idx + 23 <= s.length && s[idx + 19] == '.' && isDigits(s, idx + 20, 3)) 23 else 19
        }
        // HH:mm:ss.SSS or HH:mm:ss
        if(idx + 8 <= s.length && isDigits(s, idx, 2) && s[idx + 2] == ':' && isDigits(s, idx + 3, 2) &&
            s[idx + 5] == ':' && isDigits(s, idx + 6, 2)) {
            return if(idx + 12 <= s.length && s[idx + 8] == '.' && isDigits(s, idx + 9, 3)) 12 else 8
        }
        return 0
    }

    var plainStart = 0
    var i = 0
    while(i < value.length) {
        val tsLen = timeLen(value, i)
        if(tsLen > 0 && (i == 0 || !isWord(value[i - 1]))) {
            if(plainStart < i) {
                val seg = value.substring(plainStart, i)
                if(isHeading) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(seg) } else append(seg)
            }
            withStyle(SpanStyle(color = cyan)) { append(value.substring(i, i + tsLen)) }
            i += tsLen
            plainStart = i
            continue
        }
        var matched = false
        for((tok, style) in tokenStyles) {
            if(value.startsWith(tok, i)) {
                val beforeOk = i == 0 || !isWord(value[i - 1])
                val afterIdx = i + tok.length
                val afterOk = afterIdx >= value.length || !isWord(value[afterIdx])
                if(beforeOk && afterOk) {
                    if(plainStart < i) {
                        val seg = value.substring(plainStart, i)
                        if(isHeading) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(seg) } else append(seg)
                    }
                    withStyle(style) { append(tok) }
                    i = afterIdx
                    plainStart = i
                    matched = true
                    break
                }
            }
        }
        if(!matched) i++
    }
    if(plainStart < value.length) {
        val seg = value.substring(plainStart)
        if(isHeading) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(seg) } else append(seg)
    }
}

@Composable
private fun ErrorThumbnailCard(path: String, onClick: () -> Unit) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            try { BitmapFactory.decodeFile(path)?.asImageBitmap() } catch(_: Throwable) { null }
        }
    }
    Surface(
        modifier = Modifier.width(220.dp).fillMaxHeight().clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        val img = bitmap
        if(img != null) {
            Image(img, "报错截图", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("加载中…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ErrorImagePreviewDialog(path: String, onDismiss: () -> Unit) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            try { BitmapFactory.decodeFile(path)?.asImageBitmap() } catch(_: Throwable) { null }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("报错现场截图") },
        text = {
            val img = bitmap
            if(img != null) {
                Image(img, "报错现场截图", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp))
            } else {
                Text("无法加载图片")
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
