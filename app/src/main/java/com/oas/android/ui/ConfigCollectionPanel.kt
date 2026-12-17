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
