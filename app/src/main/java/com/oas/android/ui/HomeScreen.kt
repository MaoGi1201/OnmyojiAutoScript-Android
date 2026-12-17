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

/** 工作台页签：顺序按 OASX（窄屏 任务/总览/日志/统计/资产），共五页。 */
enum class ScreenPage(val label: String) {
    OVERVIEW("总览"), TASKS("任务"), LOGS("日志"), STATS("统计"), INCOME("资产");

    companion object {
        fun of(index: Int): ScreenPage = entries[index.coerceIn(0, entries.size - 1)]
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeWorkbench(
    controller: OasController,
    wide: Boolean,
    tab: Int,
    onTab: (Int) -> Unit,
    activeTask: String?,
    onCloseTask: () -> Unit,
    onDevice: () -> Unit,
    onEdit: (String) -> Unit
) {
    var showAll by rememberSaveable { mutableStateOf(false) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var addSource by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp)) {
        HomeHeader(
            controller = controller,
            onOpenAll = { showAll = true },
            onAdd = { addSource = null; showAdd = true },
            onDuplicate = { source -> addSource = source; showAdd = true },
            onDevice = onDevice,
            onEdit = onEdit
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(8.dp))
        if(activeTask != null) {
            OasxTaskParameterPanel(
                controller = controller,
                id = activeTask,
                onBack = onCloseTask,
                showTopTitleBar = true
            )
        } else if(wide) {
            Row(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(Modifier.weight(10f).fillMaxHeight()) { OverviewColumn(controller, onDevice, onEdit) }
                Box(Modifier.weight(11f).fillMaxHeight()) { TasksColumn(controller, onEdit, onDevice) }
                Box(Modifier.weight(10f).fillMaxHeight()) { SideColumn(controller) }
            }
        } else {
            MobilePageTabs(tab, onTab)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when(ScreenPage.of(tab)) {
                    ScreenPage.OVERVIEW -> OverviewColumn(controller, onDevice, onEdit)
                    ScreenPage.TASKS -> TasksColumn(controller, onEdit, onDevice)
                    ScreenPage.LOGS -> LogCenterPanel(controller)
                    ScreenPage.STATS -> OasxPanel(Modifier.fillMaxSize()) { StatisticsPanel(controller) }
                    ScreenPage.INCOME -> OasxPanel(Modifier.fillMaxSize()) { IncomePanel(controller) }
                }
            }
        }
    }

    if(showAll) {
        AllConfigsSheet(
            controller = controller,
            onDismiss = { showAll = false },
            onOpenWorkspace = { showAll = false },
            onDevice = onDevice,
            onEdit = onEdit
        )
    }
    if(showAdd) {
        AddPresetDialog(
            suggestedName = controller.suggestPresetName(),
            existingPresets = controller.presets.map { it.name },
            initialSource = addSource,
            onPickJson = { callback -> controller.onPickJsonFile?.invoke(callback) },
            onDismiss = { showAdd = false; addSource = null },
            onConfirm = { name, source, importJson ->
                showAdd = false
                addSource = null
                controller.createPreset(name, source, importJson) { onTab(ScreenPage.TASKS.ordinal) }
            }
        )
    }
}

/** 窄屏页签行：OASX 手机端为五等宽块（任务/总览/日志/统计/资产），默认落在「任务」。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MobilePageTabs(tab: Int, onTab: (Int) -> Unit) {
    val current = ScreenPage.of(tab)
    val teal = oasxTeal()
    val order = listOf(ScreenPage.TASKS, ScreenPage.OVERVIEW, ScreenPage.LOGS, ScreenPage.STATS, ScreenPage.INCOME)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        order.forEach { page ->
            val selected = page == current
            Surface(
                onClick = { onTab(page.ordinal) },
                modifier = Modifier.weight(1f).height(OasDesignTokens.Size.accountTab),
                shape = RoundedCornerShape(OasDesignTokens.Radius.button),
                color = if(selected) oasxTealDim() else MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    if(selected) teal.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        page.label,
                        fontSize = 13.sp,
                        fontWeight = if(selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if(selected) teal else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
            }
        }
    }
}


/** 任务列（窄屏任务页 / 宽屏中栏）：日期分布 + 今日调度队列，结构与 OASX _TasksColumn 一致。 */
@Composable
internal fun TasksColumn(controller: OasController, onEdit: (String) -> Unit, onDevice: () -> Unit) {
    var dayIndex by rememberSaveable { mutableIntStateOf(0) }
    val schedulable = remember(controller.tasks) {
        controller.tasks.filter { it.enabled && it.runnable }
    }

    Column(
        Modifier.fillMaxSize().fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        DateDistributionCard(schedulable, dayIndex) { dayIndex = it }
        OasxPanel(Modifier.weight(1f).fillMaxWidth()) {
            TaskStatusPanel(controller, onEdit, onDevice, dayIndex)
        }
    }
}

/** 队列面板工具栏已并入 OasxPanelToolbar（TaskScreen.kt），此函数保留空位说明以免误引用。 */

/** 宽屏右栏：日志 / 统计 / 资产 三选一（OASX _RightColumn）。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SideColumn(controller: OasController) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    val labels = listOf("日志", "统计", "资产")

    OasCard(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                labels.forEachIndexed { index, label ->
                    val selected = sub == index
                    Surface(
                        onClick = { sub = index },
                        shape = RoundedCornerShape(8.dp),
                        color = if(selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if(selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when(sub) {
                    0 -> LogCenterPanel(controller)
                    1 -> OasxPanel(Modifier.fillMaxSize()) { StatisticsPanel(controller) }
                    else -> OasxPanel(Modifier.fillMaxSize()) { IncomePanel(controller) }
                }
            }
        }
    }
}

@Composable
private fun BulkQuickButton(iconRes: Int, tooltip: String, loading: Boolean, enabled: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled && !loading, modifier = Modifier.size(40.dp)) {
        if(loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(painterResource(iconRes), tooltip, modifier = Modifier.size(22.dp))
    }
}

// ConfigStateBadge retired: the config card now carries the same information through the
// device-link square (teal when healthy, amber when Shizuku/engine is missing).

internal fun toggleScriptPower(controller: OasController, onDevice: () -> Unit) {
    if(controller.active) {
        controller.stop()
    } else if(!controller.connected || !controller.environmentReady) {
        controller.notify("请先连接 Shizuku 并准备运行环境")
        onDevice()
    } else {
        controller.start()
    }
}

@Composable
fun DeviceReadinessCard(controller: OasController, onDevice: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onDevice),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if(!controller.connected) "Shizuku ${controller.permissionText()}" else "运行屏幕：${controller.screenLabel}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(onClick = onDevice, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                Text("设备与游戏")
            }
        }
    }
}


@Composable
fun OasCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OasDesignTokens.CornerRadius.card),
        elevation = CardDefaults.cardElevation(defaultElevation = OasDesignTokens.Card.elevation),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        content = content
    )
}

@Composable
fun SectionTitle(value: String) { Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }

@Composable
fun InfoRow(title: String, value: String, status: Boolean? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(
            (if(status != null) "● " else "") + value,
            style = MaterialTheme.typography.bodyMedium,
            color = if(status == true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

