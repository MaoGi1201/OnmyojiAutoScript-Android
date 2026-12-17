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

/** 总览列（窄屏总览页 / 宽屏左栏）：配置卡 + 任务目录，结构与 OASX _OverviewColumn 一致。 */
@Composable
internal fun OverviewColumn(controller: OasController, onDevice: () -> Unit, onEdit: (String) -> Unit) {
    // Today's totals feed the config card strip; only refetch when the config changed.
    LaunchedEffect(controller.activePreset) {
        val current = controller.statsDay
        if(current == null || current.scriptName != controller.activePreset) {
            controller.loadStats(java.time.LocalDate.now().toString())
        }
    }

    Column(
        Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ActiveConfigCard(controller, onDevice, onEdit)
        OasxPanel(Modifier.weight(1f).fillMaxWidth()) {
            TaskScreen(controller, onEdit)
        }
    }
}

/** 配置卡（OASX _CurrentConfigCard，152dp）：名称与启停 / 下一个任务 / 今日三项统计。 */
@Composable
private fun ActiveConfigCard(controller: OasController, onDevice: () -> Unit, onEdit: (String) -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    val hasBulkTasks = controller.tasks.any { it.enabled && it.runnable && it.schedulable }
    val bulkIdle = controller.bulkMode == "none"
    val runningTask = controller.tasks.firstOrNull { it.running }
    val nextTask = controller.tasks
        .filter { it.enabled && it.runnable && !it.running }
        .minByOrNull { it.nextRun }
    val nextText = when {
        runningTask != null -> runningTask.title
        nextTask != null -> listOf(formatOasxClockOnly(nextTask.nextRun), nextTask.title)
            .filter { it.isNotBlank() }.joinToString(" ")
        else -> ""
    }
    val stats = controller.statsDay
    val teal = oasxTeal()
    // Green while the device chain is healthy, amber when Shizuku or the engine is missing.
    val deviceHealthy = controller.connected && controller.environmentReady

    Surface(
        modifier = Modifier.fillMaxWidth().height(152.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.card),
        color = oasxCard(),
        border = BorderStroke(1.dp, oasxBorder())
    ) {
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                // Row 1: name + rename pencil, device link, bulk actions, start/stop.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .weight(1f)
                            // OASX `_CurrentConfigCard`: 点名称是重命名（运行中禁用），不是打开脚本配置。
                            .clickable(enabled = !controller.active) { renaming = true }
                            .padding(vertical = 2.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            controller.activePreset.ifBlank { "未选择配置" },
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Spacer(Modifier.width(6.dp))
                        Icon(Icons.Default.Edit, "重命名", modifier = Modifier.size(13.dp), tint = oasxText3())
                    }
                    Spacer(Modifier.width(8.dp))
                    ConfigSquareButton(
                        icon = {
                            Icon(
                                painterResource(R.drawable.ic_oasx_devices),
                                "设备与游戏",
                                Modifier.size(15.dp),
                                tint = if(deviceHealthy) teal else oasxStateYellow()
                            )
                        },
                        linked = deviceHealthy,
                        onClick = onDevice
                    )
                    Spacer(Modifier.width(4.dp))
                    ConfigSquareButton(
                        icon = { BulkQuickGlyph(R.drawable.ic_oasx_flash_on, bulkIdle && hasBulkTasks) },
                        loading = controller.bulkMode == "runNow",
                        enabled = bulkIdle && hasBulkTasks,
                        onClick = { controller.bulkQuickSchedule(true) }
                    )
                    Spacer(Modifier.width(4.dp))
                    ConfigSquareButton(
                        icon = { BulkQuickGlyph(R.drawable.ic_oasx_schedule, bulkIdle && hasBulkTasks) },
                        loading = controller.bulkMode == "waitNow",
                        enabled = bulkIdle && hasBulkTasks,
                        onClick = { controller.bulkQuickSchedule(false) }
                    )
                    Spacer(Modifier.width(8.dp))
                    ConfigActionButton(
                        label = if(controller.active) "停止配置" else "启动配置",
                        filled = true,
                        danger = controller.active,
                        onClick = { toggleScriptPower(controller, onDevice) }
                    )
                }
                Spacer(Modifier.height(8.dp))
                // Row 2: running task or the next scheduled one, plus the schedule editor.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if(runningTask != null) "当前" else "下一个",
                        fontSize = 12.sp,
                        color = if(runningTask != null) oasxStateGreen() else oasxText3()
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        nextText.ifBlank { "没有已排期任务" },
                        fontSize = 12.5.sp,
                        fontWeight = if(runningTask != null) FontWeight.Medium else FontWeight.Normal,
                        color = if(nextText.isBlank()) oasxText3() else if(runningTask != null) MaterialTheme.colorScheme.onSurface else oasxText2(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    // OASX `_CurrentConfigCard.onAdjust`: opens the config of the task the
                    // card is currently talking about (running one, else the next scheduled).
                    val adjustTarget = runningTask ?: nextTask
                    ConfigActionButton(
                        label = "调整计划",
                        filled = false,
                        enabled = adjustTarget != null,
                        onClick = { adjustTarget?.let { onEdit(it.id) } }
                    )
                }
            }
            HorizontalDivider(color = oasxBorder())
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ConfigStatCell("今日运行", stats?.let { formatStatsDuration(it.totalRuntimeSeconds) } ?: "--", Modifier.weight(1f))
                Box(Modifier.width(1.dp).height(26.dp).background(oasxBorder()))
                ConfigStatCell("任务次数", stats?.totalTaskRunCount?.toString() ?: "--", Modifier.weight(1f))
                Box(Modifier.width(1.dp).height(26.dp).background(oasxBorder()))
                ConfigStatCell("战斗场次", stats?.totalBattleCount?.toString() ?: "--", Modifier.weight(1f))
            }
        }
    }

    if(renaming) {
        RenamePresetDialog(
            oldName = controller.activePreset,
            onDismiss = { renaming = false },
            onConfirm = { name -> renaming = false; controller.renamePreset(controller.activePreset, name) }
        )
    }
}

/** OASX `_RunButton` / `_PillButton`: both are 78×30 so the two rows' right edges line up. */
@Composable
private fun ConfigActionButton(
    label: String,
    filled: Boolean,
    danger: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val teal = oasxTeal()
    val fill = when {
        !filled -> androidx.compose.ui.graphics.Color.Transparent
        danger -> oasxRed()
        else -> teal
    }
    val stroke = when {
        !filled -> oasxBorder()
        danger -> oasxRed()
        else -> teal
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.width(78.dp).height(30.dp),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = fill,
        border = BorderStroke(1.dp, stroke)
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 12.5.sp,
                fontWeight = if(filled) FontWeight.SemiBold else FontWeight.Normal,
                color = when {
                    !enabled -> oasxText3()
                    !filled -> oasxText2()
                    danger -> androidx.compose.ui.graphics.Color.White
                    else -> androidx.compose.ui.graphics.Color.White
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 28×28 square used by the device link and the two bulk actions. */
@Composable
private fun ConfigSquareButton(
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
    enabled: Boolean = true,
    loading: Boolean = false,
    linked: Boolean = false
) {
    val teal = oasxTeal()
    Surface(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = Modifier.size(OasDesignTokens.Size.iconButton),
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = if(linked) oasxTealDim() else oasxSurface2(),
        border = BorderStroke(1.dp, if(linked) teal.copy(alpha = 0.5f) else oasxBorder())
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if(loading) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = teal)
            else icon()
        }
    }
}

/** OASX `_DoubleIcon`: two offset copies of the glyph to read as "all". */
@Composable
private fun BulkQuickGlyph(iconRes: Int, enabled: Boolean) {
    val tint = if(enabled) oasxTeal() else oasxText3()
    Box(Modifier.size(20.dp, 18.dp)) {
        Icon(
            painterResource(iconRes),
            null,
            modifier = Modifier.align(Alignment.BottomStart).size(13.dp),
            tint = tint.copy(alpha = 0.5f)
        )
        Icon(painterResource(iconRes), null, modifier = Modifier.align(Alignment.TopEnd).size(14.dp), tint = tint)
    }
}

@Composable
private fun ConfigStatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier.padding(vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            label,
            fontSize = 10.5.sp,
            color = oasxText3(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            value,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Tabular figures keep the three cells from jittering as numbers change.
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum")
        )
    }
}
