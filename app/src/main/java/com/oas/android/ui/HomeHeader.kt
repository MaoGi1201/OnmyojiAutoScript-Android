// OASX 0.3.25 dashboard_home_header.dart (account tabs & all-configs panel) adapted for native Android.
package com.oas.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.oas.android.R

/** OASX ScriptState mapping: running = green, warning = yellow, idle = grey. */
internal fun presetRunning(controller: OasController, preset: PresetItem): Boolean =
    preset.running || (controller.active && preset.name == controller.runningPreset)

/**
 * 只有「配置在跑、但设备桥已断开」才算异常。未连接 Shizuku 的待跑配置属于常态，
 * 不应让顶栏一直挂警示色。
 */
internal fun presetAbnormal(controller: OasController, preset: PresetItem): Boolean =
    preset.running && !controller.connected

/**
 * OASX 0.3.25 顶栏（高 46）：横向配置标签 + 「全部 N」。
 * 窄屏（< 700dp）与 OASX 一致，隐藏新增按钮，新增入口收在「全部 N」面板里。
 */
@Composable
fun HomeHeader(
    controller: OasController,
    onOpenAll: () -> Unit,
    onAdd: () -> Unit,
    onDuplicate: (String) -> Unit,
    onDevice: () -> Unit,
    onEdit: (String) -> Unit
) {
    val compact = LocalConfiguration.current.screenWidthDp < 700
    val presets = controller.presets.ifEmpty {
        listOf(PresetItem(controller.activePreset, active = true, running = controller.active, previewType = "none", previewId = "", previewTitle = "", previewTime = ""))
    }
    val abnormal = presets.count { presetAbnormal(controller, it) }

    Row(
        Modifier.fillMaxWidth().height(OasDesignTokens.Size.header).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LazyRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            items(presets, key = { it.name }) { preset ->
                PresetTab(controller, preset, onDuplicate, onDevice, onEdit)
            }
            if(!compact) {
                item {
                    IconButton(
                        onClick = onAdd,
                        enabled = !controller.active && !controller.presetBusy,
                        modifier = Modifier.size(OasDesignTokens.Size.accountTab)
                    ) {
                        Icon(Icons.Default.Add, "新增脚本预设", modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        Spacer(Modifier.width(6.dp))
        AllConfigsButton(presets.size, abnormal, onOpenAll)
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun PresetTab(
    controller: OasController,
    preset: PresetItem,
    onDuplicate: (String) -> Unit,
    onDevice: () -> Unit,
    onEdit: (String) -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    val scheme = MaterialTheme.colorScheme
    val active = preset.name == controller.activePreset
    val running = presetRunning(controller, preset)
    val abnormal = presetAbnormal(controller, preset)
    val teal = oasxTeal()
    val dot = when {
        running -> oasxStateGreen()
        abnormal -> oasxStateYellow()
        else -> scheme.outline
    }

    Box {
        Surface(
            shape = RoundedCornerShape(OasDesignTokens.Radius.menu),
            color = if(active) oasxTealDim() else scheme.surfaceContainerLow,
            border = BorderStroke(
                if(active) 1.5.dp else 1.dp,
                if(active) teal.copy(alpha = 0.55f) else scheme.outlineVariant
            ),
            modifier = Modifier
                .height(OasDesignTokens.Size.accountTab)
                .combinedClickable(
                    enabled = !controller.presetBusy,
                    onClick = { controller.selectPreset(preset.name) },
                    onLongClick = { menu = true }
                )
        ) {
            Row(
                Modifier.padding(horizontal = 9.dp).fillMaxHeight(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(8.dp))
                Text(
                    preset.name,
                    fontSize = 13.sp,
                    fontWeight = if(active) FontWeight.SemiBold else FontWeight.Normal,
                    color = if(active) teal else scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                // OASX 0.3.25 keeps a 28dp power key inside every account tab.
                Surface(
                    onClick = {
                        if(running) controller.stop()
                        else controller.selectPreset(preset.name) { toggleScriptPower(controller, onDevice) }
                    },
                    enabled = !controller.presetBusy,
                    shape = RoundedCornerShape(OasDesignTokens.Radius.button),
                    color = if(running || abnormal) dot.copy(alpha = 0.14f) else scheme.surfaceContainerHighest,
                    border = BorderStroke(
                        1.dp,
                        if(running || abnormal) dot.copy(alpha = 0.6f) else scheme.outlineVariant
                    ),
                    modifier = Modifier.size(OasDesignTokens.Size.iconButton)
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_oasx_power),
                            if(running) "停止该配置" else "启动该配置",
                            modifier = Modifier.size(14.dp),
                            tint = if(running || abnormal) dot else scheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("复制为新配置") }, enabled = !controller.active, onClick = { menu = false; onDuplicate(preset.name) })
            DropdownMenuItem(text = { Text("重命名") }, enabled = !controller.active, onClick = { menu = false; renaming = true })
            DropdownMenuItem(text = { Text("导出配置") }, onClick = { menu = false; controller.exportPreset(preset.name) })
            DropdownMenuItem(
                text = { Text("删除") },
                enabled = !controller.active && controller.presets.size > 1,
                onClick = { menu = false; deleting = true }
            )
            HorizontalDivider()
            DropdownMenuItem(text = { Text("游戏设置") }, onClick = { menu = false; controller.selectPreset(preset.name) { onEdit("GlobalGame") } })
            DropdownMenuItem(text = { Text("脚本与调度") }, onClick = { menu = false; controller.selectPreset(preset.name) { onEdit("Script") } })
        }
    }

    if(renaming) {
        RenamePresetDialog(
            oldName = preset.name,
            onDismiss = { renaming = false },
            onConfirm = { newName -> renaming = false; controller.renamePreset(preset.name, newName) }
        )
    }
    if(deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除") },
            text = { Text("确定要删除预设 \"${preset.name}\" 吗？") },
            confirmButton = {
                Button(onClick = { deleting = false; controller.deletePreset(preset.name) }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } }
        )
    }
}

/** 顶栏「全部 N」：有配置异常时转为警示色，与 OASX 0.3.25 的黄色角标语义一致。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AllConfigsButton(count: Int, abnormal: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val warn = abnormal > 0
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(OasDesignTokens.Radius.button),
        color = if(warn) scheme.errorContainer else scheme.surfaceContainerLow,
        border = BorderStroke(1.dp, if(warn) scheme.error.copy(alpha = 0.45f) else scheme.outlineVariant),
        modifier = Modifier.height(OasDesignTokens.Size.accountTab)
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp).fillMaxHeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("全部", fontSize = 13.sp, color = if(warn) scheme.onErrorContainer else scheme.onSurfaceVariant)
            Spacer(Modifier.width(5.dp))
            Text(
                count.toString(),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if(warn) scheme.onErrorContainer else scheme.onSurfaceVariant
            )
        }
    }
}

/** 全部配置面板：网格一览 + 搜索筛选 + JSON 导入导出，内容复用 ConfigCollectionPanel。 */
@Composable
fun AllConfigsSheet(
    controller: OasController,
    onDismiss: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onDevice: () -> Unit,
    onEdit: (String) -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(OasDesignTokens.Radius.dialog),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = 2.dp
        ) {
            Box(Modifier.fillMaxSize()) {
                ConfigCollectionPanel(
                    controller = controller,
                    activeHighlight = true,
                    onOpenWorkspace = onOpenWorkspace,
                    onDevice = onDevice,
                    onEdit = onEdit
                )
            }
        }
    }
}
