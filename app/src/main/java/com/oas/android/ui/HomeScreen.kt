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

private enum class ScriptStateFilter(val label: String) {
    ALL("全部"), RUNNING("运行中"), STOPPED("已停止"), ABNORMAL("异常")
}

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

@Composable
internal fun ConfigCollectionPanel(
    controller: OasController,
    activeHighlight: Boolean,
    onOpenWorkspace: () -> Unit,
    onDevice: () -> Unit,
    onEdit: (String) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ScriptStateFilter.ALL) }
    var filterMenu by remember { mutableStateOf(false) }
    var showAddDialog by remember { mutableStateOf(false) }
    var renamingTarget by remember { mutableStateOf<String?>(null) }
    var deletingTarget by remember { mutableStateOf<String?>(null) }

    fun isPresetRunning(preset: PresetItem): Boolean =
        preset.running || (controller.active && preset.name == controller.runningPreset)

    fun presetState(preset: PresetItem): ScriptStateFilter = when {
        isPresetRunning(preset) -> ScriptStateFilter.RUNNING
        preset.active && !controller.connected -> ScriptStateFilter.ABNORMAL
        else -> ScriptStateFilter.STOPPED
    }

    val allPresets = controller.presets.ifEmpty {
        listOf(PresetItem(controller.activePreset, active = true, running = controller.active, previewType = "none", previewId = "", previewTitle = "", previewTime = ""))
    }
    val runningCount = allPresets.count { presetState(it) == ScriptStateFilter.RUNNING }
    val abnormalCount = allPresets.count { presetState(it) == ScriptStateFilter.ABNORMAL }
    val stoppedCount = allPresets.count { presetState(it) == ScriptStateFilter.STOPPED }
    val visiblePresets = allPresets.filter { preset ->
        (filter == ScriptStateFilter.ALL || presetState(preset) == filter) &&
            (query.isBlank() || preset.name.contains(query.trim(), ignoreCase = true))
    }

    OasCard(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val sepColor = MaterialTheme.colorScheme.outline
                Text(
                    buildAnnotatedString {
                        append("脚本列表 ")
                        withStyle(SpanStyle(color = OasDesignTokens.StatusColors.RunningAccent, fontWeight = FontWeight.SemiBold)) { append(runningCount.toString()) }
                        withStyle(SpanStyle(color = sepColor, fontWeight = FontWeight.SemiBold)) { append("/") }
                        withStyle(SpanStyle(color = sepColor, fontWeight = FontWeight.SemiBold)) { append(stoppedCount.toString()) }
                        withStyle(SpanStyle(color = sepColor, fontWeight = FontWeight.SemiBold)) { append("/") }
                        withStyle(SpanStyle(color = OasDesignTokens.StatusColors.AbnormalAccent, fontWeight = FontWeight.SemiBold)) { append(abnormalCount.toString()) }
                    },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = controller::refresh, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Refresh, "刷新任务", modifier = Modifier.size(20.dp))
                }
                IconButton(onClick = onDevice, modifier = Modifier.size(36.dp)) {
                    Icon(
                        painterResource(R.drawable.ic_oasx_devices), "设备与游戏",
                        modifier = Modifier.size(20.dp),
                        tint = if(controller.connected && controller.environmentReady) MaterialTheme.colorScheme.primary else OasDesignTokens.StatusColors.AbnormalAccent
                    )
                }
                IconButton(
                    onClick = { showAddDialog = true },
                    enabled = !controller.active && !controller.presetBusy,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(Icons.Default.Add, "新增脚本预设", modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("搜索脚本", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(20.dp)) },
                    trailingIcon = if(query.isNotEmpty()) {
                        { IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清除搜索") } }
                    } else null,
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                Box {
                    IconButton(onClick = { filterMenu = true }) {
                        Icon(
                            painterResource(R.drawable.ic_oasx_filter_list),
                            "筛选状态",
                            tint = if(filter != ScriptStateFilter.ALL) MaterialTheme.colorScheme.primary else LocalContentColor.current
                        )
                    }
                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                        ScriptStateFilter.entries.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        option.label,
                                        fontWeight = if(option == filter) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if(option == filter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                },
                                onClick = { filter = option; filterMenu = false }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if(visiblePresets.isEmpty()) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text("没有匹配的脚本", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    items(visiblePresets, key = { it.name }) { preset ->
                        var tileMenu by remember(preset.name) { mutableStateOf(false) }
                        val state = presetState(preset)
                        val accentColor = when(state) {
                            ScriptStateFilter.RUNNING -> OasDesignTokens.StatusColors.RunningAccent
                            ScriptStateFilter.ABNORMAL -> OasDesignTokens.StatusColors.AbnormalAccent
                            else -> MaterialTheme.colorScheme.outline
                        }
                        val isSelected = preset.name == controller.activePreset
                        val tileBg = if(activeHighlight && isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.24f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLowest
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            color = tileBg,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .height(IntrinsicSize.Min)
                                    .clickable { controller.selectPreset(preset.name, onOpenWorkspace) }
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .width(6.dp)
                                        .fillMaxHeight(0.8f)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(accentColor)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(preset.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    Spacer(Modifier.height(6.dp))
                                    when(preset.previewType) {
                                        "running" -> TaskPreviewRow(R.drawable.ic_oasx_flash_on, OasDesignTokens.StatusColors.Running, preset.previewTitle)
                                        "pending" -> TaskPreviewRow(R.drawable.ic_oasx_layers, OasDesignTokens.StatusColors.Pending, preset.previewTitle)
                                        "waiting" -> {
                                            val time = formatOasxClockOnly(preset.previewTime)
                                            val text = if(time.isNotBlank()) "${preset.previewTitle} $time" else preset.previewTitle
                                            TaskPreviewRow(R.drawable.ic_oasx_schedule, OasDesignTokens.StatusColors.Waiting, text)
                                        }
                                        else -> Text("没有任务", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                val runningNow = isPresetRunning(preset)
                                IconButton(
                                    onClick = {
                                        if(runningNow) controller.stop()
                                        else controller.selectPreset(preset.name) { toggleScriptPower(controller, onDevice) }
                                    },
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_oasx_power),
                                        if(runningNow) "停止脚本" else "启动脚本",
                                        modifier = Modifier.size(22.dp),
                                        tint = if(runningNow) OasDesignTokens.StatusColors.Running else LocalContentColor.current
                                    )
                                }
                                Box {
                                    IconButton(onClick = { tileMenu = true }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.MoreVert, "配置操作", modifier = Modifier.size(18.dp))
                                    }
                                    DropdownMenu(expanded = tileMenu, onDismissRequest = { tileMenu = false }) {
                                        DropdownMenuItem(text = { Text("进入工作台") }, onClick = { tileMenu = false; controller.selectPreset(preset.name, onOpenWorkspace) })
                                        DropdownMenuItem(text = { Text("重命名") }, enabled = !controller.active, onClick = { tileMenu = false; renamingTarget = preset.name })
                                        DropdownMenuItem(text = { Text("导出配置") }, onClick = { tileMenu = false; controller.exportPreset(preset.name) })
                                        DropdownMenuItem(text = { Text("删除") }, enabled = !controller.active && allPresets.size > 1, onClick = { tileMenu = false; deletingTarget = preset.name })
                                        HorizontalDivider()
                                        DropdownMenuItem(text = { Text("设备与游戏") }, onClick = { tileMenu = false; onDevice() })
                                        DropdownMenuItem(text = { Text("游戏设置") }, onClick = { tileMenu = false; controller.selectPreset(preset.name) { onEdit("GlobalGame") } })
                                        DropdownMenuItem(text = { Text("脚本与调度") }, onClick = { tileMenu = false; controller.selectPreset(preset.name) { onEdit("Script") } })
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
            if(!controller.connected || !controller.environmentReady) {
                Spacer(Modifier.height(10.dp))
                DeviceReadinessCard(controller, onDevice)
            }
        }
    }

    if(showAddDialog) {
        AddPresetDialog(
            suggestedName = controller.suggestPresetName(),
            existingPresets = allPresets.map { it.name },
            onPickJson = { cb -> controller.onPickJsonFile?.invoke(cb) },
            onDismiss = { showAddDialog = false },
            onConfirm = { name, source, importJson ->
                showAddDialog = false
                controller.createPreset(name, source, importJson) { onOpenWorkspace() }
            }
        )
    }
    renamingTarget?.let { oldName ->
        RenamePresetDialog(
            oldName = oldName,
            onDismiss = { renamingTarget = null },
            onConfirm = { newName ->
                renamingTarget = null
                controller.renamePreset(oldName, newName)
            }
        )
    }
    deletingTarget?.let { targetName ->
        AlertDialog(
            onDismissRequest = { deletingTarget = null },
            title = { Text("删除") },
            text = { Text("确定要删除预设 \"$targetName\" 吗？") },
            confirmButton = {
                Button(onClick = { deletingTarget = null; controller.deletePreset(targetName) }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { deletingTarget = null }) { Text("取消") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddPresetDialog(
    suggestedName: String,
    existingPresets: List<String>,
    onPickJson: ((String, String) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (name: String, source: String?, importJson: String?) -> Unit,
    initialSource: String? = null
) {
    var name by remember { mutableStateOf(suggestedName) }
    val templateChoices = remember(existingPresets) { listOf("__template__" to "默认模板 (template)") + existingPresets.map { it to it } }
    var selectedSource by remember { mutableStateOf(initialSource ?: "__template__") }
    var expandedDropdown by remember { mutableStateOf(false) }
    var pickedFileName by remember { mutableStateOf<String?>(null) }
    var importedJson by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新增配置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("新名称", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                Text("从已有配置复制", style = MaterialTheme.typography.labelLarge)
                ExposedDropdownMenuBox(
                    expanded = expandedDropdown,
                    onExpandedChange = { expandedDropdown = !expandedDropdown }
                ) {
                    val label = templateChoices.firstOrNull { it.first == selectedSource }?.second ?: selectedSource
                    OutlinedTextField(
                        value = label,
                        onValueChange = {},
                        readOnly = true,
                        singleLine = true,
                        enabled = importedJson.isBlank(),
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expandedDropdown) },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    )
                    ExposedDropdownMenu(expanded = expandedDropdown, onDismissRequest = { expandedDropdown = false }) {
                        templateChoices.forEach { (key, title) ->
                            DropdownMenuItem(
                                text = { Text(title) },
                                onClick = { selectedSource = key; expandedDropdown = false }
                            )
                        }
                    }
                }
                Text("导入 JSON（可选）", style = MaterialTheme.typography.labelLarge)
                OutlinedButton(
                    onClick = {
                        onPickJson { fileName, content ->
                            pickedFileName = fileName
                            importedJson = content
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(painterResource(R.drawable.ic_oasx_download), null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(pickedFileName ?: "选择配置文件 (.json)")
                }
                OutlinedTextField(
                    value = importedJson,
                    onValueChange = { importedJson = it },
                    placeholder = { Text("或直接粘贴完整配置 JSON") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val clean = name.trim()
                    if(clean.isNotEmpty()) {
                        onConfirm(clean, selectedSource, importedJson.takeIf { it.isNotBlank() })
                    }
                },
                enabled = name.trim().isNotEmpty()
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun RenamePresetDialog(
    oldName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(oldName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("新名称") },
                singleLine = true,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = { val clean = name.trim(); if(clean.isNotEmpty() && clean != oldName) onConfirm(clean) },
                enabled = name.trim().isNotEmpty() && name.trim() != oldName
            ) { Text("确定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun TaskPreviewRow(iconRes: Int, tint: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(iconRes), null, modifier = Modifier.size(14.dp), tint = tint)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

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
private fun LogCenterPanel(controller: OasController) {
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
private fun OasxLogLineText(line: String, wrapLines: Boolean) {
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

@Composable
fun ScreenDestination(controller: OasController, onDevice: () -> Unit) {
    // Landscape: the phone is functioning as a handheld screen, so the preview gets the whole
    // canvas and the controls move to a narrow rail. Logs are deliberately omitted here - the
    // point of this mode is screen real estate.
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    if(landscape) {
        Row(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        ) {
            Box(Modifier.weight(1f).fillMaxHeight()) { GamePreview(controller, fill = true) }
            Column(
                Modifier.width(76.dp).fillMaxHeight().padding(horizontal = 6.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if(controller.active) {
                    FilledTonalButton(
                        onClick = controller::stop,
                        enabled = !controller.stopping,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(4.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(painterResource(R.drawable.ic_oasx_power), "停止", modifier = Modifier.size(22.dp))
                    }
                } else if(controller.connected && controller.environmentReady) {
                    OutlinedButton(
                        onClick = controller::release,
                        enabled = !controller.busy,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("释放", style = MaterialTheme.typography.labelMedium) }
                } else {
                    OutlinedButton(
                        onClick = onDevice,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("设备", style = MaterialTheme.typography.labelMedium) }
                }
                if(!controller.mode) {
                    OutlinedButton(
                        onClick = controller::captureVirtualScreen,
                        enabled = controller.connected && controller.environmentReady && !controller.capturingScreenshot,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(if(controller.capturingScreenshot) "…" else "截图", style = MaterialTheme.typography.labelMedium) }
                }
                OutlinedButton(
                    onClick = controller::toggleFloatingBall,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(vertical = 10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if(controller.floatingBallVisible) "收球" else "悬浮", style = MaterialTheme.typography.labelMedium) }
            }
        }
        return
    }
    val listState = rememberLazyListState()
    val infoLines = remember(controller.logLines, controller.message) {
        if(controller.logLines.isNotEmpty()) controller.logLines
        else listOfNotNull(controller.message.takeIf { it.isNotBlank() })
    }
    LaunchedEffect(infoLines.size) {
        if(infoLines.isNotEmpty()) listState.scrollToItem(infoLines.lastIndex)
    }

    Column(Modifier.fillMaxSize().padding(8.dp)) {
        OasCard(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxSize().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GamePreview(controller)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if(controller.active) {
                        Button(
                            onClick = controller::stop,
                            enabled = !controller.stopping,
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(painterResource(R.drawable.ic_oasx_power), null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if(controller.stopping) "正在停止…" else "停止 · ${controller.activePreset}",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    } else if(controller.connected && controller.environmentReady) {
                        OutlinedButton(
                            onClick = controller::release,
                            enabled = !controller.busy,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("释放虚拟屏", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    } else {
                        OutlinedButton(
                            onClick = onDevice,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("设备与游戏", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    if(!controller.mode) {
                        OutlinedButton(
                            onClick = controller::captureVirtualScreen,
                            enabled = controller.connected && controller.environmentReady && !controller.capturingScreenshot,
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(if(controller.capturingScreenshot) "截图中…" else "截图", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                    OutlinedButton(
                        onClick = controller::toggleFloatingBall,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text(if(controller.floatingBallVisible) "关闭悬浮球" else "打开悬浮球", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "实时日志 · ${controller.activePreset}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        when {
                            // A run belonging to another config must not read as "this config is
                            // running" - the task list here will legitimately show 待运行.
                            controller.runningElsewhere -> "运行中（${controller.runningPreset}）"
                            controller.active -> "运行中"
                            controller.environmentReady -> "已就绪"
                            else -> controller.screenLabel
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if(controller.active) OasDesignTokens.StatusColors.Running else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                ) {
                    if(infoLines.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("暂无运行日志", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        SelectionContainer {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(10.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                items(infoLines) { line ->
                                    OasxLogLineText(line = line, wrapLines = true)
                                }
                            }
                        }
                    }
                }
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
